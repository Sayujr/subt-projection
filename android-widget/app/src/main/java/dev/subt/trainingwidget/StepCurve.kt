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
    fun draw(det: WorkoutDetail.Detail, st: WorkoutDetail.Step, wPx: Int, d: Float): android.graphics.Bitmap? {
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

        // heart-rate strip against 155–172
        var top = pH + gap
        if (hasHr) {
            val hv = hr.filterNotNull()
            val hMin = minOf(hv.minOrNull()!!, HR_LO - 10); val hMax = maxOf(hv.maxOrNull()!!, HR_HI + 5)
            fun yH(v: Double) = top + hH * (1 - ((v - hMin) / (hMax - hMin))).toFloat()
            c.drawRect(0f, yH(HR_HI), wPx.toFloat(), yH(HR_LO), Paint().apply { color = 0x26FF7A90 })
            val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66FF7A90; strokeWidth = 1 * d; pathEffect = DashPathEffect(floatArrayOf(4 * d, 3 * d), 0f) }
            c.drawLine(0f, yH(HR_HI), wPx.toFloat(), yH(HR_HI), dash); c.drawLine(0f, yH(HR_LO), wPx.toFloat(), yH(HR_LO), dash)
            txt.textAlign = Paint.Align.LEFT
            c.drawText("Heart rate", 2 * d, top + 10 * d, txt)
            txt.textAlign = Paint.Align.RIGHT
            c.drawText("${HR_HI.toInt()}", wPx - 2 * d, yH(HR_HI) - 2 * d, txt)
            c.drawText("${HR_LO.toInt()}", wPx - 2 * d, yH(HR_LO) + 10 * d, txt)
            val hp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = HEART; strokeWidth = 1.6f * d }
            for (i in 1 until n) { val a = hr[i - 1] ?: continue; val b = hr[i] ?: continue; c.drawLine(x(i - 1), yH(a), x(i), yH(b), hp) }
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
