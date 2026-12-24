package dev.subt.trainingwidget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import kotlin.math.roundToInt

/**
 * The power curve under a step on the workout page, an extra to the step rows (which never change):
 * power through the step against its target band (green in, amber under, red over), heart rate against
 * 155–172 under it. A tap opens or closes a step's curve; the "All curves" switch opens every work step's.
 */
object StepCurve {
    const val HR_LO = 155.0
    const val HR_HI = 172.0

    /**
     * Heart-rate colours by what the step is. Only the two or three lines of each scheme are drawn; the colour of the line does the rest.
     *  SubT work: under 155 grey · 155–164 yellow · 165–172 green · over 172–174 orange · over 174–176 dark orange · over 176 red (lines 155, 165, 172).
     *  Easy runs, warm-ups, cool-downs, recoveries: under 125 green · 125–134 light green · 135–144 orange · 145+ red (lines 125, 135).
     *  Long runs: under 125 grey · 125–134 yellow · 135–144 dark green · 145 to LT1 lime · over LT1 red (lines 135, LT1).
     *  Test steps (time trials, races, CP tests): the [TestHr] scale, under 165 red up to 200+ reddish gold (lines 165, 172, 177).
     */
    enum class HrScheme { SUBT, EASY, LONG, TEST }

    const val C_GREY = 0xFF7D828E.toInt(); const val C_YELLOW = 0xFFFABE32.toInt(); const val C_GREEN = 0xFF34C77B.toInt()
    const val C_LIGHT_GREEN = 0xFF8CE1AA.toInt(); const val C_DARK_GREEN = 0xFF1E965A.toInt(); const val C_LIME = 0xFFB4C83C.toInt()
    const val C_ORANGE = 0xFFF5A04A.toInt(); const val C_DARK_ORANGE = 0xFFE2693C.toInt(); const val C_RED = 0xFFE05050.toInt()

    fun hrLines(s: HrScheme, lt1: Double): List<Double> = when (s) {
        HrScheme.SUBT -> listOf(155.0, 165.0, 172.0)
        HrScheme.EASY -> listOf(125.0, 135.0)
        HrScheme.LONG -> listOf(135.0, lt1)
        HrScheme.TEST -> TestHr.LINES
    }

    fun hrColor(h: Double, s: HrScheme, lt1: Double): Int = when (s) {
        HrScheme.SUBT -> when { h < 155 -> C_GREY; h < 165 -> C_YELLOW; h <= 172 -> C_GREEN; h <= 174 -> C_ORANGE; h <= 176 -> C_DARK_ORANGE; else -> C_RED }
        HrScheme.EASY -> when { h < 125 -> C_GREEN; h < 135 -> C_LIGHT_GREEN; h < 145 -> C_ORANGE; else -> C_RED }
        HrScheme.LONG -> when { h < 125 -> C_GREY; h < 135 -> C_YELLOW; h < 145 -> C_DARK_GREEN; h <= lt1 -> C_LIME; else -> C_RED }
        HrScheme.TEST -> TestHr.color(h)
    }

    /** Warm-ups, cool-downs and recoveries are easy; a Test step is Test; a long run is long; work in a SubT workout, or at 85%+ of CP, is SubT; the rest is easy. */
    fun scheme(det: WorkoutDetail.Detail, st: WorkoutDetail.Step): HrScheme {
        if (st.kind == WorkoutDetail.Kind.WARMUP || st.kind == WorkoutDetail.Kind.COOLDOWN || st.kind == WorkoutDetail.Kind.RECOVERY) return HrScheme.EASY
        if (st.isTest) return HrScheme.TEST
        if (Zones.isLong(det.name, det.date, det.seconds)) return HrScheme.LONG
        if (SubtWorkouts.isSubtWorkout(det.name) && (st.isWork || st.isTest)) return HrScheme.SUBT
        val ftp = det.ftp; val lo = st.loW; val hi = st.hiW
        if (ftp != null && ftp > 0 && lo != null && hi != null && !st.hrTarget && (lo + hi) / 2 >= 0.85 * ftp) return HrScheme.SUBT
        return HrScheme.EASY
    }

    private const val PREFS = "step_curves"
    private const val KEY_ALL = "all"

    /** What the user did to one step's curve: nothing yet, opened it by tap, or closed it by tap. */
    enum class Tap { NONE, OPEN, CLOSED }

    /** A step's curve shows when it was tapped open, or (unless tapped closed) when the switch is on and it is a work step. */
    fun isOpen(tap: Tap, allCurves: Boolean, workStep: Boolean): Boolean = when (tap) {
        Tap.OPEN -> true
        Tap.CLOSED -> false
        Tap.NONE -> allCurves && workStep
    }

    /** A tap flips what is shown now: open → closed by tap, closed → open by tap. */
    fun afterTap(shownNow: Boolean): Tap = if (shownNow) Tap.CLOSED else Tap.OPEN

    /** The step's slice of the down-sampled chart streams (power, HR), or null when the step has no samples. */
    fun slice(det: WorkoutDetail.Detail, st: WorkoutDetail.Step): Pair<List<Double?>, List<Double?>>? {
        if (st.start < 0 || st.end < st.start || det.stride <= 0) return null
        val a = (st.start / det.stride).coerceAtLeast(0)
        val b = (st.end / det.stride).coerceAtMost(minOf(det.watts.size, det.heart.size) - 1)
        if (b - a < 2) return null
        return det.watts.subList(a, b + 1) to det.heart.subList(a, b + 1)
    }

    /** Rolling mean over [n] points (nulls skipped), so the line reads like the bars' averages, not every jitter. */
    fun smooth(v: List<Double?>, n: Int): List<Double?> = v.indices.map { i ->
        var s = 0.0; var c = 0
        for (j in maxOf(0, i - n + 1)..i) { val x = v[j] ?: continue; s += x; c++ }
        if (c == 0) null else s / c
    }

    /** Band colour of one power value: in the target, under it, or over it. */
    enum class Zone { IN, UNDER, OVER, NONE }
    fun zone(p: Double?, lo: Double?, hi: Double?): Zone = when {
        p == null || lo == null || hi == null -> Zone.NONE
        p < lo -> Zone.UNDER
        p > hi -> Zone.OVER
        else -> Zone.IN
    }

    // ---------------------------------------------------------------- scrub labels (same words on every graph)

    /** "Work 3", "Warm-up": the step's kind, numbered when there is more than one of that kind. */
    fun stepName(det: WorkoutDetail.Detail, st: WorkoutDetail.Step): String {
        val same = det.steps.filter { it.kind == st.kind }
        return if (same.size > 1) "${st.kind.label} ${same.indexOf(st) + 1}" else st.kind.label
    }

    /** The step a down-sampled chart point [i] falls in. */
    fun stepAtPoint(det: WorkoutDetail.Detail, i: Int): WorkoutDetail.Step? = det.steps.firstOrNull { i * det.stride in it.start..it.end }

    fun powerLine(w: Double, lo: Double?, hi: Double?): Scrubber.Line {
        val z = zone(w, lo, hi)
        val range = if (lo != null && hi != null) "${lo.roundToInt()}–${hi.roundToInt()}" else ""
        val word = when (z) { Zone.IN -> "  in $range"; Zone.UNDER -> "  under $range"; Zone.OVER -> "  over $range"; Zone.NONE -> "" }
        return Scrubber.Line("⚡ ${w.roundToInt()} W$word", when (z) { Zone.IN -> GOOD; Zone.UNDER -> WARN; Zone.OVER -> BAD; Zone.NONE -> PLAIN })
    }

    /** Heart rate in its scheme colour, with where it sits against that scheme's lines ("under 155", "165–172", "over 172"). */
    fun hrLine(h: Double, s: HrScheme, lt1: Double): Scrubber.Line {
        val l = hrLines(s, lt1).sorted()
        val where = when {
            h < l.first() -> "under ${l.first().roundToInt()}"
            h > l.last() -> "over ${l.last().roundToInt()}"
            else -> { val k = l.indexOfLast { it <= h }.coerceAtMost(l.size - 2); "${l[k].roundToInt()}–${l[k + 1].roundToInt()}" }
        }
        return Scrubber.Line("♥ ${h.roundToInt()} bpm  $where", hrColor(h, s, lt1))
    }

    /** What the scrub shows on a step's curve at bitmap x [bx] (same layout as [draw]). */
    fun scrub(det: WorkoutDetail.Detail, st: WorkoutDetail.Step, wPx: Int, d: Float, lt1: Double, bx: Float): Scrubber.Info? {
        val (pw0, hr) = slice(det, st) ?: return null
        if (pw0.none { it != null }) return null
        val pw = smooth(pw0, maxOf(1, (10.0 / det.stride).roundToInt()))
        val band = !st.hrTarget && st.loW != null && st.hiW != null
        val lo = if (band) st.loW else null
        val hi = if (band) st.hiW else null
        val hasHr = hr.count { it != null } >= hr.size / 3
        val pH = 70 * d; val hH = if (hasHr) 40 * d else 0f; val gap = 6 * d
        val n = pw.size
        val vals = pw.filterNotNull()
        var pMin = vals.minOrNull()!!; var pMax = vals.maxOrNull()!!
        if (band) { pMin = minOf(pMin, lo!! - 15); pMax = maxOf(pMax, hi!! + 15) }
        if (band) pMin = maxOf(pMin, lo!! - 40)
        if (pMax - pMin < 20) { pMax += 10; pMin -= 10 }
        fun yP(v: Double) = pH * (1 - ((v.coerceIn(pMin, pMax) - pMin) / (pMax - pMin))).toFloat()
        val i = Scrubber.nearest(bx, n, 0f, wPx.toFloat())
        val x = wPx * i / (n - 1).toFloat()
        val dots = ArrayList<Scrubber.Dot>(); val lines = ArrayList<Scrubber.Line>()
        lines += Scrubber.Line("${SubtModel.time((i * det.stride).toDouble())} into ${stepName(det, st)}")
        pw[i]?.let { v -> val pl = powerLine(v, lo, hi); dots += Scrubber.Dot(yP(v), pl.color); lines += pl }
        if (hasHr) {
            val hv = hr.filterNotNull(); val sch = scheme(det, st); val marks = hrLines(sch, lt1)
            val hMin = minOf(hv.minOrNull()!!, marks.first() - 10); val hMax = maxOf(hv.maxOrNull()!!, marks.last() + 5)
            val top = pH + gap
            hr[i]?.let { v -> val hl = hrLine(v, sch, lt1); dots += Scrubber.Dot(top + hH * (1 - ((v - hMin) / (hMax - hMin))).toFloat(), hl.color); lines += hl }
        }
        return Scrubber.Info(x, dots, lines)
    }

    // ---------------------------------------------------------------- saved state (this phone only)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun allCurves(ctx: Context) = prefs(ctx).getBoolean(KEY_ALL, false)
    fun setAllCurves(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(KEY_ALL, on).apply()

    fun taps(ctx: Context, actId: String): MutableMap<Int, Tap> {
        val p = prefs(ctx)
        val m = mutableMapOf<Int, Tap>()
        p.getStringSet("open_$actId", emptySet())!!.mapNotNull { it.toIntOrNull() }.forEach { m[it] = Tap.OPEN }
        p.getStringSet("closed_$actId", emptySet())!!.mapNotNull { it.toIntOrNull() }.forEach { m[it] = Tap.CLOSED }
        return m
    }

    fun saveTaps(ctx: Context, actId: String, taps: Map<Int, Tap>) {
        prefs(ctx).edit()
            .putStringSet("open_$actId", taps.filterValues { it == Tap.OPEN }.keys.map { it.toString() }.toSet())
            .putStringSet("closed_$actId", taps.filterValues { it == Tap.CLOSED }.keys.map { it.toString() }.toSet())
            .apply()
    }

    // ---------------------------------------------------------------- drawing

    private const val GOOD = 0xFF3DD68C.toInt()
    private const val WARN = 0xFFFFC53D.toInt()
    private const val BAD = 0xFFFF7A7A.toInt()
    private const val PLAIN = 0xFF78AAE6.toInt()
    private const val FAINT = 0xFF6B7386.toInt()
    private const val HEART = 0xFFFF7A90.toInt()

    /**
     * The curve for one step, [wPx] wide: a power strip (with the band when the step has a power target),
     * a heart-rate strip when there is HR, and a minute axis. Null when the step has no power samples.
     */
    fun draw(det: WorkoutDetail.Detail, st: WorkoutDetail.Step, wPx: Int, d: Float, lt1: Double = 153.0): android.graphics.Bitmap? {
        val (pw0, hr) = slice(det, st) ?: return null
        if (pw0.none { it != null }) return null
        // about 10 s of smoothing whatever the stride
        val pw = smooth(pw0, maxOf(1, (10.0 / det.stride).roundToInt()))
        val band = !st.hrTarget && st.loW != null && st.hiW != null
        val lo = if (band) st.loW else null
        val hi = if (band) st.hiW else null
        val hasHr = hr.count { it != null } >= hr.size / 3
        val pH = 70 * d; val hH = if (hasHr) 40 * d else 0f; val gap = 6 * d; val axis = 16 * d
        val h = (pH + (if (hasHr) gap + hH else 0f) + gap + axis).roundToInt()
        val bmp = Bitmap.createBitmap(wPx, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val n = pw.size
        fun x(i: Int) = wPx * i / (n - 1).toFloat()
        val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = FAINT; textSize = 10 * d }

        // power strip: range padded around the band (or the data)
        val vals = pw.filterNotNull()
        var pMin = vals.minOrNull()!!; var pMax = vals.maxOrNull()!!
        if (band) { pMin = minOf(pMin, lo!! - 15); pMax = maxOf(pMax, hi!! + 15) }
        // keep a band readable: clip deep drops (stops) rather than squash the band to a sliver
        if (band) pMin = maxOf(pMin, lo!! - 40)
        if (pMax - pMin < 20) { pMax += 10; pMin -= 10 }
        fun yP(v: Double) = pH * (1 - ((v.coerceIn(pMin, pMax) - pMin) / (pMax - pMin))).toFloat()
        if (band) {
            c.drawRect(0f, yP(hi!!), wPx.toFloat(), yP(lo!!), Paint().apply { color = 0x2A3DD68C })
            val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x993DD68C.toInt(); strokeWidth = 1 * d }
            c.drawLine(0f, yP(hi), wPx.toFloat(), yP(hi), edge); c.drawLine(0f, yP(lo), wPx.toFloat(), yP(lo), edge)
            txt.textAlign = Paint.Align.RIGHT
            c.drawText(hi.roundToInt().toString(), wPx - 2 * d, yP(hi) - 3 * d, txt)
            c.drawText(lo.roundToInt().toString(), wPx - 2 * d, yP(lo) + 11 * d, txt)
        }
        txt.textAlign = Paint.Align.LEFT
        c.drawText("Power", 2 * d, 11 * d, txt)
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2.2f * d; strokeCap = Paint.Cap.ROUND }
        for (i in 1 until n) {
            val a = pw[i - 1] ?: continue; val b = pw[i] ?: continue
            line.color = when (zone((a + b) / 2, lo, hi)) { Zone.IN -> GOOD; Zone.UNDER -> WARN; Zone.OVER -> BAD; Zone.NONE -> PLAIN }
            c.drawLine(x(i - 1), yP(a), x(i), yP(b), line)
        }

        // heart-rate strip: coloured by band, with only the scheme's lines
        var top = pH + gap
        if (hasHr) {
            val hv = hr.filterNotNull()
            val sch = scheme(det, st)
            val marks = hrLines(sch, lt1)
            val hMin = minOf(hv.minOrNull()!!, marks.first() - 10); val hMax = maxOf(hv.maxOrNull()!!, marks.last() + 5)
            fun yH(v: Double) = top + hH * (1 - ((v - hMin) / (hMax - hMin))).toFloat()
            val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x669AA3B2; strokeWidth = 1 * d; pathEffect = DashPathEffect(floatArrayOf(4 * d, 3 * d), 0f) }
            for (m in marks) c.drawLine(0f, yH(m), wPx.toFloat(), yH(m), dash)
            txt.textAlign = Paint.Align.LEFT
            c.drawText("Heart rate", 2 * d, top + hH - 2 * d, txt)
            // labels: the top one above its line, the bottom one below, a middle one on the line (cut out of the dashes)
            val lab = Paint(txt).apply { textSize = 9 * d; textAlign = Paint.Align.RIGHT }
            marks.forEachIndexed { i, m ->
                val y = when (i) { marks.lastIndex -> yH(m) - 2 * d; 0 -> yH(m) + 9 * d; else -> yH(m) + 3 * d }
                c.drawText(m.roundToInt().toString(), wPx - 2 * d, y, lab)
            }
            val hp = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.8f * d; strokeCap = Paint.Cap.ROUND }
            for (i in 1 until n) {
                val a = hr[i - 1] ?: continue; val b = hr[i] ?: continue
                hp.color = hrColor((a + b) / 2, sch, lt1)
                c.drawLine(x(i - 1), yH(a), x(i), yH(b), hp)
            }
            top += hH + gap
        }

        // minute axis
        val sec = (n - 1) * det.stride
        val stepMin = when { sec <= 8 * 60 -> 1; sec <= 20 * 60 -> 2; sec <= 45 * 60 -> 5; else -> 10 }
        txt.textAlign = Paint.Align.CENTER
        var m = 0
        while (m * 60 <= sec) {
            val px = wPx * (m * 60f / sec.coerceAtLeast(1))
            txt.textAlign = if (m == 0) Paint.Align.LEFT else if (px > wPx - 20 * d) Paint.Align.RIGHT else Paint.Align.CENTER
            c.drawText(if (m == 0) "0" else "$m", px.coerceAtMost(wPx.toFloat()), top + 11 * d, txt)
            m += stepMin
        }
        txt.textAlign = Paint.Align.RIGHT
        return bmp
    }
}
