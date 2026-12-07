package dev.subt.trainingwidget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** The chart on the "what if" pages: history, the plan (faded when a what-if is drawn over it), the what-if dashed. */
object WhatIfCharts {
    const val ALT = 0xFFFFC53D.toInt()
    const val GREEN = 0xFF3DD68C.toInt()
    private const val LABEL = 0xFF6B7386.toInt()
    private const val RED = 0xFFFF7A7A.toInt()

    private fun fade(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)

    /**
     * [hist]: the last weeks of real days. [base]: the plan from today. [alt]: the what-if (null = plan only).
     * [fadePlan]: draw the plan faint (what-if pages); false keeps it strong (the "with vs without doubles" page).
     */
    fun top(
        hist: List<Day>, base: WhatIf.Series, alt: WhatIf.Series?, skipped: List<LocalDate>, until: LocalDate,
        w: Int, h: Int, density: Float, fadePlan: Boolean, altColor: Int = ALT,
    ): Bitmap {
        val bmp = Bitmap.createBitmap(w.coerceAtLeast(40), h.coerceAtLeast(40), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); val d = density
        val histDays = hist.mapNotNull { day -> runCatching { LocalDate.parse(day.date) }.getOrNull()?.let { it to day } }
        if (histDays.isEmpty()) return bmp
        val start = histDays.first().first
        val today = base.dates.first()
        val end = base.dates.last().let { if (it.isAfter(until)) until else it }
        val span = max(1L, ChronoUnit.DAYS.between(start, end)).toFloat()
        val left = 22f * d; val right = bmp.width - 4f * d
        val axisH = 14f * d
        val chartH = bmp.height - axisH
        val gap = 6f * d
        val topB = (chartH - gap) * 0.6f
        val fit = RectF(left, 10f * d, right, topB)
        val frm = RectF(left, topB + gap, right, chartH)
        fun x(dt: LocalDate) = left + ChronoUnit.DAYS.between(start, dt) / span * (right - left)

        val fut = base.dates.indices.filter { !base.dates[it].isAfter(end) }
        val altIdx = alt?.let { a -> a.dates.indices.filter { !a.dates[it].isAfter(end) } } ?: emptyList()
        val vals = histDays.flatMap { listOf(it.second.ctl, it.second.atl) } + fut.flatMap { listOf(base.ctl[it], base.atl[it]) } +
            altIdx.flatMap { listOf(alt!!.ctl[it], alt.atl[it]) }
        var lo = vals.min(); var hi = vals.max(); val pad = (hi - lo) * 0.06 + 0.5; lo -= pad; hi += pad
        val forms = histDays.map { it.second.form } + fut.map { FormCalc.of(base.ctl[it], base.atl[it]) } + altIdx.map { FormCalc.of(alt!!.ctl[it], alt.atl[it]) }
        var flo = min(forms.min(), -12.0); var fhi = max(forms.max(), 7.0); val fp = (fhi - flo) * 0.05; flo -= fp; fhi += fp
        fun yF(v: Double) = (fit.bottom - (v - lo) / (hi - lo) * (fit.bottom - fit.top)).toFloat()
        fun yM(v: Double) = (frm.bottom - (v - flo) / (fhi - flo) * (frm.bottom - frm.top)).toFloat()
        val yFn: (Double) -> Float = { yF(it) }; val yMn: (Double) -> Float = { yM(it) }

        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = LABEL; textSize = 9.5f * d }
        val grid = Paint().apply { color = 0x229AA3B2; strokeWidth = 1f }
        for (k in 0..3) { val v = lo + (hi - lo) * (k + 0.5) / 4; c.drawLine(left, yF(v), right, yF(v), grid); c.drawText(Math.round(v).toString(), 0f, yF(v) + 3.5f * d, text) }
        // Form: grey zone band −10..+5
        c.drawRect(left, yM(5.0), right, yM(-10.0), Paint().apply { color = 0x1AFFFFFF })
        for (v in listOf(-10, 0, 5)) c.drawText((if (v > 0) "+$v" else "$v") + FormCalc.unit, 0f, yM(v.toDouble()) + 3.5f * d, text)

        fun stroke(col: Int, wd: Float, dash: Boolean) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = wd * d; color = col; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
            if (dash) pathEffect = DashPathEffect(floatArrayOf(4f * d, 3f * d), 0f)
        }
        fun path(pts: List<Pair<LocalDate, Double>>, y: (Double) -> Float) = Path().apply { pts.forEachIndexed { i, (dt, v) -> if (i == 0) moveTo(x(dt), y(v)) else lineTo(x(dt), y(v)) } }
        val last = histDays.last().second
        val planA = if (alt != null && fadePlan) 0x66 else 0xFF
        fun histPts(pick: (Day) -> Double) = histDays.map { it.first to pick(it.second) }
        fun planPts(pick: (Int) -> Double) = fut.map { base.dates[it] to pick(it) }
        fun join(h: List<Pair<LocalDate, Double>>, f: List<Pair<LocalDate, Double>>) = h.takeLast(1) + f

        // shading between the Fitness lines
        if (alt != null && altIdx.size > 1) {
            val a = Path()
            val n = min(fut.size, altIdx.size)
            for (i in 0 until n) { val xx = x(base.dates[fut[i]]); if (i == 0) a.moveTo(xx, yF(base.ctl[fut[i]])) else a.lineTo(xx, yF(base.ctl[fut[i]])) }
            for (i in n - 1 downTo 0) a.lineTo(x(alt.dates[altIdx[i]]), yF(alt.ctl[altIdx[i]]))
            a.close()
            c.drawPath(a, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fade(altColor, 0x33) })
        }
        // today
        c.drawLine(x(today), 0f, x(today), chartH, Paint().apply { color = 0x55FFFFFF; strokeWidth = 1f * d })
        c.drawText("today", (x(today) - text.measureText("today") - 3f * d).coerceAtLeast(left), 8f * d, Paint(text).apply { color = 0xFFF2F4F8.toInt() })
        c.drawText(if (alt != null && fadePlan) "plan · what if" else "plan", x(today) + 3f * d, 8f * d, text)

        // history (solid) then the plan
        c.drawPath(path(histPts { it.atl }, yFn), stroke(FormColors.FATIGUE, 1.6f, false))
        c.drawPath(path(histPts { it.ctl }, yFn), stroke(FormColors.FITNESS, 2.2f, false))
        c.drawPath(path(histPts { it.form }, yMn), stroke(0xFFF2F4F8.toInt(), 1.5f, false))
        val ctlH = histPts { it.ctl }; val atlH = histPts { it.atl }; val frH = histPts { it.form }
        c.drawPath(path(join(atlH, planPts { base.atl[it] }), yFn), stroke(fade(FormColors.FATIGUE, planA), 1.4f, true))
        c.drawPath(path(join(ctlH, planPts { base.ctl[it] }), yFn), stroke(fade(FormColors.FITNESS, planA), 2f, true))
        c.drawPath(path(join(frH, planPts { FormCalc.of(base.ctl[it], base.atl[it]) }), yMn), stroke(fade(0xFFF2F4F8.toInt(), planA), 1.4f, true))
        if (alt != null) {
            fun altPts(pick: (Int) -> Double) = altIdx.map { alt.dates[it] to pick(it) }
            c.drawPath(path(join(atlH, altPts { alt.atl[it] }), yFn), stroke(fade(altColor, 0xAA), 1.3f, true))
            c.drawPath(path(join(ctlH, altPts { alt.ctl[it] }), yFn), stroke(altColor, 2.2f, true))
            c.drawPath(path(join(frH, altPts { FormCalc.of(alt.ctl[it], alt.atl[it]) }), yMn), stroke(fade(altColor, 0xCC), 1.5f, true))
        }
        // ✕ on the skipped days
        val xp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = RED; textSize = 11f * d; isFakeBoldText = true; textAlign = Paint.Align.CENTER }
        for (s in skipped) if (!s.isBefore(start) && !s.isAfter(end)) c.drawText("✕", x(s), fit.top + 2f * d, xp)
        // dates
        val df = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())
        var dt = start.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY))
        var lastEdge = -1e9f
        while (!dt.isAfter(end)) {
            val xx = x(dt); val t = dt.format(df)
            if (xx - lastEdge > text.measureText(t) + 14f * d && xx + text.measureText(t) / 2 < bmp.width) {
                c.drawText(t, xx - text.measureText(t) / 2, bmp.height - 2f * d, text); lastEdge = xx
            }
            dt = dt.plusDays(14)
        }
        return bmp
    }

    private fun plotLeft(d: Float) = 26f * d
    private fun plotRight(w: Int, d: Float) = w - 6f * d

    /** The date under a touch at [xBmp] (bitmap pixels) on a [focus] chart [w] wide, drawn from [start] to [end]. */
    fun dateAt(xBmp: Float, w: Int, density: Float, start: LocalDate, end: LocalDate): LocalDate {
        val left = plotLeft(density); val right = plotRight(w, density)
        val span = max(1L, ChronoUnit.DAYS.between(start, end))
        val f = ((xBmp - left) / (right - left)).coerceIn(0f, 1f)
        return start.plusDays(Math.round(f * span).toLong())
    }

    /**
     * The what-if chart: Fitness only, about a week of the past then the future from [start] to [end], the y axis zoomed to the Fitness
     * values in view. The plan is a solid line (faint under a what-if, [fadePlan]), the what-if dashed with the gap between shaded.
     * [highlight] draws a crosshair and dots on that day (the scrub).
     */
    fun focus(
        hist: List<Day>, base: WhatIf.Series, alt: WhatIf.Series?, skipped: List<LocalDate>, start: LocalDate, end: LocalDate,
        w: Int, h: Int, density: Float, fadePlan: Boolean, altColor: Int = ALT, highlight: LocalDate? = null,
    ): Bitmap {
        val bmp = Bitmap.createBitmap(w.coerceAtLeast(40), h.coerceAtLeast(40), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); val d = density
        val today = base.dates.first()
        val histDays = hist.mapNotNull { day ->
            runCatching { LocalDate.parse(day.date) }.getOrNull()?.takeIf { !it.isBefore(start) && !it.isAfter(today) }?.let { it to day }
        }
        val span = max(1L, ChronoUnit.DAYS.between(start, end)).toFloat()
        val left = plotLeft(d); val right = plotRight(bmp.width, d)
        val top = 12f * d; val bottom = bmp.height - 14f * d
        fun x(dt: LocalDate) = left + ChronoUnit.DAYS.between(start, dt) / span * (right - left)
        val fut = base.dates.indices.filter { !base.dates[it].isAfter(end) }
        val altIdx = alt?.let { a -> a.dates.indices.filter { !a.dates[it].isAfter(end) } } ?: emptyList()
        val vals = histDays.map { it.second.ctl } + fut.map { base.ctl[it] } + altIdx.map { alt!!.ctl[it] }
        if (vals.isEmpty()) return bmp
        var lo = vals.min(); var hi = vals.max()
        if (hi - lo < 3.0) { val m = (hi + lo) / 2; lo = m - 1.5; hi = m + 1.5 }
        val pad = (hi - lo) * 0.12; lo -= pad; hi += pad
        fun y(v: Double) = (bottom - (v - lo) / (hi - lo) * (bottom - top)).toFloat()

        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = LABEL; textSize = 9.5f * d }
        val grid = Paint().apply { color = 0x229AA3B2; strokeWidth = 1f }
        for (k in 0..3) {
            val v = lo + (hi - lo) * (k + 0.5) / 4
            c.drawLine(left, y(v), right, y(v), grid)
            c.drawText(if (hi - lo < 8) String.format(Locale.US, "%.1f", v) else Math.round(v).toString(), 0f, y(v) + 3.5f * d, text)
        }
        fun stroke(col: Int, wd: Float, dash: Boolean) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = wd * d; color = col; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
            if (dash) pathEffect = DashPathEffect(floatArrayOf(5f * d, 4f * d), 0f)
        }
        fun path(pts: List<Pair<LocalDate, Double>>) = Path().apply { pts.forEachIndexed { i, (dt, v) -> if (i == 0) moveTo(x(dt), y(v)) else lineTo(x(dt), y(v)) } }
        val ctlH = histDays.map { it.first to it.second.ctl }
        val planPts = fut.map { base.dates[it] to base.ctl[it] }
        val altPts = altIdx.map { alt!!.dates[it] to alt.ctl[it] }
        val planA = if (alt != null && fadePlan) 0x66 else 0xFF

        // the gap between plan and what-if
        if (alt != null && altIdx.size > 1) {
            val a = Path()
            val n = min(fut.size, altIdx.size)
            for (i in 0 until n) { val xx = x(base.dates[fut[i]]); if (i == 0) a.moveTo(xx, y(base.ctl[fut[i]])) else a.lineTo(xx, y(base.ctl[fut[i]])) }
            for (i in n - 1 downTo 0) a.lineTo(x(alt.dates[altIdx[i]]), y(alt.ctl[altIdx[i]]))
            a.close()
            c.drawPath(a, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fade(altColor, 0x33) })
        }
        // today
        c.drawLine(x(today), 0f, x(today), bottom, Paint().apply { color = 0x55FFFFFF; strokeWidth = 1f * d })
        c.drawText("today", (x(today) - text.measureText("today") - 3f * d).coerceAtLeast(left), 8f * d, Paint(text).apply { color = 0xFFF2F4F8.toInt() })
        c.drawText(if (alt != null && fadePlan) "plan · what if" else "plan", x(today) + 3f * d, 8f * d, text)
        // history, the plan, the what-if
        c.drawPath(path(ctlH), stroke(FormColors.FITNESS, 2.2f, false))
        c.drawPath(path(ctlH.takeLast(1) + planPts), stroke(fade(FormColors.FITNESS, planA), 2f, false))
        if (alt != null) c.drawPath(path(ctlH.takeLast(1) + altPts), stroke(altColor, 2.4f, true))
        // ✕ on the skipped days
        val xp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = RED; textSize = 11f * d; isFakeBoldText = true; textAlign = Paint.Align.CENTER }
        for (sk in skipped) if (!sk.isBefore(start) && !sk.isAfter(end)) c.drawText("✕", x(sk), top + 2f * d, xp)
        // the scrub crosshair
        if (highlight != null && !highlight.isBefore(start) && !highlight.isAfter(end)) {
            c.drawLine(x(highlight), 0f, x(highlight), bottom, Paint().apply { color = 0x99FFFFFF.toInt(); strokeWidth = 1.2f * d })
            fun dot(v: Double?, col: Int) {
                if (v == null) return
                c.drawCircle(x(highlight), y(v), 4.6f * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF222733.toInt() })
                c.drawCircle(x(highlight), y(v), 3.2f * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col })
            }
            val h0 = histDays.firstOrNull { it.first == highlight }?.second?.ctl
            dot(base.ctlOn(highlight) ?: h0, FormColors.FITNESS)
            if (alt != null) dot(alt.ctlOn(highlight), altColor)
        }
        // dates along the bottom: weekly for a short window, else every two weeks
        val df = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())
        val step = if (span <= 42f) 7L else 14L
        var dt = start.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY))
        var lastEdge = -1e9f
        while (!dt.isAfter(end)) {
            val xx = x(dt); val t = dt.format(df)
            if (xx - lastEdge > text.measureText(t) + 14f * d && xx + text.measureText(t) / 2 < bmp.width) {
                c.drawText(t, xx - text.measureText(t) / 2, bmp.height - 2f * d, text); lastEdge = xx
            }
            dt = dt.plusDays(step)
        }
        return bmp
    }
}
