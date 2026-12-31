package dev.subt.trainingwidget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * The planner's graph: Fitness as it was, your plan as it stands (grey, dashed), the "no dip" line (white) and up to three
 * ticked scenarios over each other. One scenario can be made bold; the others then fade. Drag to read every line on a day.
 */
object PlannerChart {
    const val INK = 0xFFF2F4F8.toInt()
    const val PLAN = 0xFF9C9C9C.toInt()
    private const val GRID = 0x339AA3B2
    private const val LABEL = 0xFF9AA3B2.toInt()
    /** One colour per ticked scenario, by its place in the list. */
    val SLOTS = intArrayOf(0xFF338CED.toInt(), 0xFFE76624.toInt(), 0xFF00A888.toInt())

    /** [marks]: days with a faster session, a small tick at the foot of the graph. */
    class Line(val name: String, val color: Int, val series: Planner.Series, val marks: List<LocalDate> = emptyList())

    private fun fade(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)
    private fun f1(v: Double) = String.format(Locale.US, "%.1f", v)

    fun render(d: Planner.Data, dip: Planner.Dip?, plan: Planner.Series, lines: List<Line>, bold: Int?, until: LocalDate, w: Int, h: Int, density: Float): Bitmap {
        val bmp = Bitmap.createBitmap(w.coerceAtLeast(40), h.coerceAtLeast(40), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val dn = density
        val first = d.rows.minOf { it.date }
        val start = maxOf(first, (dip?.start ?: d.today).minusDays(21))
        val end = minOf(maxOf(until, d.today.plusDays(14)), d.last)
        val left = 26f * dn; val right = bmp.width - 34f * dn; val top = 8f * dn; val bottom = bmp.height - 18f * dn
        val span = ChronoUnit.DAYS.between(start, end).coerceAtLeast(1).toFloat()
        fun x(date: LocalDate): Float = left + ChronoUnit.DAYS.between(start, date) / span * (right - left)

        val yesterday = d.today.minusDays(1)
        val hist = d.rows.filter { !it.date.isBefore(start) && !it.date.isAfter(yesterday) }.map { it.date to it.ctl }
        fun fut(s: Planner.Series) = s.dates.indices.filter { !s.dates[it].isAfter(end) }.map { s.dates[it] to s.ctl[it] }
        val planPts = fut(plan)
        val linePts = lines.map { fut(it.series) }
        val dipPts = dip?.line?.entries?.filter { !it.key.isBefore(start) && !it.key.isAfter(end) }?.map { it.key to it.value }.orEmpty()
        val all = hist.map { it.second } + planPts.map { it.second } + linePts.flatten().map { it.second } + dipPts.map { it.second }
        if (all.isEmpty()) return bmp
        var lo = all.min(); var hi = all.max()
        if (hi - lo < 6) { val m = (hi + lo) / 2; lo = m - 3; hi = m + 3 }
        val pad = (hi - lo) * 0.08; lo -= pad; hi += pad
        fun y(v: Double): Float = (bottom - (v - lo) / (hi - lo) * (bottom - top)).toFloat()

        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = LABEL; textSize = 10f * dn }
        val grid = Paint().apply { color = GRID; strokeWidth = 1f }
        for (k in 0..3) {
            val v = lo + (hi - lo) * (k + 0.5) / 4
            c.drawLine(left, y(v), right, y(v), grid)
            c.drawText(Math.round(v).toString(), 0f, y(v) + 3.5f * dn, text)
        }
        // the dip, shaded, and where Fitness stood before it
        if (dip != null) {
            val a = maxOf(dip.start, start); val b = minOf(dip.end, end)
            if (!b.isBefore(a)) c.drawRect(x(a), top, x(b), bottom, Paint().apply { color = 0x0DFFFFFF })
            c.drawLine(x(maxOf(dip.start.minusDays(1), start)), y(dip.before), right, y(dip.before), Paint().apply { color = 0x889AA3B2.toInt(); strokeWidth = 1f * dn; pathEffect = DashPathEffect(floatArrayOf(4f * dn, 4f * dn), 0f) })
        }
        // races: the weeks for a faster session, the taper, and a flag on the day
        for (r in XFactor.aims(d)) {
            fun band(a: LocalDate, b: LocalDate, col: Int) { val p = maxOf(a, start); val q = minOf(b, end); if (p.isBefore(q)) c.drawRect(x(p), top, x(q), bottom, Paint().apply { color = col }) }
            r.from?.let { band(it, r.taperFrom, 0x1FD28E05) }
            band(r.taperFrom, r.date, 0x2600A888)
            if (!r.date.isBefore(start) && !r.date.isAfter(end)) {
                c.drawLine(x(r.date), top, x(r.date), bottom, Paint().apply { color = INK; strokeWidth = 1.4f * dn })
                val t = "⚑ ${r.name.take(18)}"; val tw = text.measureText(t)
                c.drawText(t, (x(r.date) - tw - 4f * dn).coerceAtLeast(left), top + 9f * dn, text)
            }
        }
        lines.forEachIndexed { i, ln -> for (m in ln.marks) if (!m.isBefore(start) && !m.isAfter(end))
            c.drawLine(x(m), bottom - 6f * dn - i * 5f * dn, x(m), bottom - i * 5f * dn, Paint().apply { color = ln.color; strokeWidth = 2.4f * dn }) }
        if (!d.today.isBefore(start) && !d.today.isAfter(end)) c.drawLine(x(d.today), top, x(d.today), bottom, Paint().apply { color = 0x55FFFFFF; strokeWidth = 1.2f * dn })

        fun stroke(col: Int, wd: Float, dash: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = wd * dn; color = col; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
            if (dash) pathEffect = DashPathEffect(floatArrayOf(5f * dn, 4f * dn), 0f)
        }
        fun path(pts: List<Pair<LocalDate, Double>>) = Path().apply { pts.forEachIndexed { i, (dt, v) -> if (i == 0) moveTo(x(dt), y(v)) else lineTo(x(dt), y(v)) } }
        val join = hist.takeLast(1)
        if (dipPts.isNotEmpty()) c.drawPath(path(listOfNotNull(dip?.let { dp -> dp.start.minusDays(1).takeIf { !it.isBefore(start) }?.let { it to dp.before } }) + dipPts), stroke(INK, 1.8f))
        c.drawPath(path(hist), stroke(PLAN, 2.2f))
        c.drawPath(path(join + planPts), stroke(if (bold != null) fade(PLAN, 0x99) else PLAN, 2f, dash = true))
        lines.forEachIndexed { i, ln ->
            val on = bold == null || bold == i
            c.drawPath(path(join + linePts[i]), stroke(if (on) ln.color else fade(ln.color, 0x55), if (bold == i) 3.2f else 2.4f))
        }
        // the value each line ends on, kept apart when they crowd
        class End(val v: Double, val col: Int, var yy: Float)
        val ends = ArrayList<End>()
        dipPts.lastOrNull()?.let { ends += End(it.second, INK, y(it.second)) }
        planPts.lastOrNull()?.let { ends += End(it.second, PLAN, y(it.second)) }
        linePts.forEachIndexed { i, p -> p.lastOrNull()?.let { ends += End(it.second, lines[i].color, y(it.second)) } }
        val gap = 11f * dn
        val sorted = ends.sortedBy { it.yy }
        for (i in 1 until sorted.size) if (sorted[i].yy - sorted[i - 1].yy < gap) sorted[i].yy = sorted[i - 1].yy + gap
        val over = (sorted.lastOrNull()?.yy ?: 0f) - bottom
        if (over > 0) sorted.forEach { it.yy -= over }
        val endText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10.5f * dn; isFakeBoldText = true; color = INK }
        for (e in sorted) {
            c.drawCircle(right + 5f * dn, e.yy - 1f * dn, 2.6f * dn, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = e.col })
            c.drawText(f1(e.v), right + 10f * dn, e.yy + 3f * dn, endText)
        }
        // axis
        val df = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
        c.drawText(start.format(df), left, bmp.height - 3f * dn, text)
        val et = end.format(df); c.drawText(et, right - text.measureText(et), bmp.height - 3f * dn, text)
        if (d.today.isAfter(start) && d.today.isBefore(end)) {
            val tx = x(d.today) - text.measureText("today") / 2
            if (tx > left + 44f * dn && tx + text.measureText("today") < right - 44f * dn) c.drawText("today", tx, bmp.height - 3f * dn, text)
        }
        // one touch point per day, with every line's value
        val dayFmt = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
        val histBy = hist.toMap(); val planBy = planPts.toMap(); val dipBy = dipPts.toMap(); val lineBy = linePts.map { it.toMap() }
        val hits = ArrayList<ChartHits.Hit>()
        var day = start
        while (!day.isAfter(end)) {
            val dots = ArrayList<Scrubber.Dot>(); val rows = ArrayList<Scrubber.Line>()
            rows += Scrubber.Line(day.format(dayFmt))
            dipBy[day]?.let { dots += Scrubber.Dot(y(it), INK); rows += Scrubber.Line("No dip ${f1(it)}", INK) }
            lines.forEachIndexed { i, ln -> lineBy[i][day]?.let { dots += Scrubber.Dot(y(it), ln.color); rows += Scrubber.Line("${ln.name} ${f1(it)}", ln.color) } }
            (histBy[day] ?: planBy[day])?.let { dots += Scrubber.Dot(y(it), PLAN); rows += Scrubber.Line((if (histBy[day] != null) "Fitness " else "Plan ") + f1(it), PLAN) }
            if (dots.isNotEmpty()) hits += ChartHits.Hit(x(day), dots.first().y, rows.joinToString(" · ") { it.text }, INK, dots, rows)
            day = day.plusDays(1)
        }
        ChartHits.put(bmp, hits)
        return bmp
    }
}
