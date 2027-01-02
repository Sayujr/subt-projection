package dev.subt.trainingwidget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** The reports' wheel, balance and swiping month charts, held against what the switch at the top says ([ReportCompare]). */
internal object CompareInk {
    const val PLAN = 0xFFFFD60A.toInt(); const val BEST = 0xFFEEF0F5.toInt(); const val BEFORE = 0xFF8B93A5.toInt(); const val BED = 0xFF1A1F2B.toInt(); const val CARD = 0xFF232733.toInt()
    /** Duller than [c], for what didn't reach its mark. */
    fun dull(c: Int, t: Float = 0.52f) = Rep.mix(CARD, c, t)
}

/**
 * The whole month in one picture: one slice a day, clockwise from the top. Runs outside (full colour = reached, duller = short, dashed =
 * a planned run that wasn't done), steps and sleep inside, each filling up to its mark.
 */
internal class WheelView(ctx: Context, private val l: List<Report.Day>, private val n: Int, private val big: String, private val small: String, private val w: ReportCompare.Wheel) : RepChart(ctx) {
    override fun onMeasure(w: Int, h: Int) { val x = getDefaultSize(0, w); setMeasuredDimension(x, min(x, (340 * d).roundToInt())) }
    private val r get() = min(width, height) / 2f
    fun at(x: Float, y: Float): Int? { val a = (Math.toDegrees(kotlin.math.atan2((x - width / 2f).toDouble(), (height / 2f - y).toDouble())) + 360) % 360; val k = (a / 360 * n).toInt(); return k.takeIf { kotlin.math.hypot(x - width / 2f, y - height / 2f) in r * 0.25f..r && it < l.size } }
    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f; val sw = 360f / n
        fun arc(k: Int, r0: Float, r1: Float, col: Int) { if (r1 - r0 < 0.5f) return; line(col, 1f); p.strokeCap = Paint.Cap.BUTT; p.strokeWidth = r1 - r0; val m = (r0 + r1) / 2; c.drawArc(RectF(cx - m, cy - m, cx + m, cy + m), -90 + k * sw + 0.6f, sw - 1.2f, false, p) }
        fun open(k: Int, r0: Float, r1: Float) { val a = -90 + k * sw + 1f; val s = sw - 2f; val q = Path(); q.arcTo(RectF(cx - r1, cy - r1, cx + r1, cy + r1), a, s, true); q.arcTo(RectF(cx - r0, cy - r0, cx + r0, cy + r0), a + s, -s, false); q.close()
            line(CompareInk.PLAN, 1.3f); p.strokeCap = Paint.Cap.BUTT; p.pathEffect = DashPathEffect(floatArrayOf(3 * d, 2.2f * d), 0f); c.drawPath(q, p) }
        val out = r - 15 * d; val base = r * 0.55f
        fun tall(v: Double) = base + max(4 * d, ((out - base) * v / w.mostLoad).toFloat())
        fun ring(k: Int, r0: Float, r1: Float, v: Int?, full: Double, col: Int) { arc(k, r0, r1, CompareInk.BED); if (v == null) return; val f = min(1.0, v / full); arc(k, r0, r0 + (r1 - r0) * f.toFloat(), if (f >= 0.999) col else CompareInk.dull(col)) }
        for (k in 0 until n) {
            val x = l.getOrNull(k)
            ring(k, r * 0.285f, r * 0.395f, x?.sleep, w.sleep, Report.SLEEP); ring(k, r * 0.415f, r * 0.525f, x?.steps, w.steps, Report.STEPS)
            val cell = w.cells.getOrNull(k)
            if (x != null && x.runLoad > 0) { val col = if (x.hard) Report.SUBT else Report.RUN; val f = w.aim[k]?.takeIf { it > 0 }?.let { x.runLoad / it } ?: 1.0
                arc(k, base, tall(x.runLoad.toDouble()), if (cell == ReportCompare.Cell.SHORT) CompareInk.dull(col, 0.2f + 0.42f * f.toFloat()) else col) }
            else if (cell == ReportCompare.Cell.MISSED) open(k, base + d, tall(w.aim[k] ?: 0.0))
            val a = Math.toRadians((-90 + (k + 0.5f) * sw).toDouble())
            if (x != null && x.gym > 0) { val gx = cx + (cos(a) * (base + 7 * d)).toFloat(); val gy = cy + (sin(a) * (base + 7 * d)).toFloat(); c.drawCircle(gx, gy, 4f * d, fill(CompareInk.CARD)); c.drawCircle(gx, gy, 3.2f * d, fill(Report.GYM)) }
            if (k == 0 || (k + 1) % 5 == 0) c.drawText("${k + 1}", cx + (cos(a) * (r - 6 * d)).toFloat(), cy + (sin(a) * (r - 6 * d)).toFloat() + 4 * d, txt(a = Paint.Align.CENTER))
        }
        val q = txt(GymColors.TEXT, 19f, Paint.Align.CENTER, true); while (q.measureText(big) > r * 0.5f && q.textSize > 10 * d) q.textSize -= d
        val sub = small.split("\n"); val up = (sub.size - 1) * 7 * d; c.drawText(big, cx, cy + 2 * d - up, q); sub.forEachIndexed { i, x -> c.drawText(x, cx, cy + (17 + 14 * i) * d - up, txt(sp = 11.5f, a = Paint.Align.CENTER)) }
    }
}

/** What full and dull look like, before each count under the wheel. */
internal class SwatchView(ctx: Context, private val a: Int, private val b: Int, private val ring: Boolean, private val missed: Boolean) : RepChart(ctx) {
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((66 * d).roundToInt(), (14 * d).roundToInt())
    override fun onDraw(c: Canvas) {
        val w = 19 * d; val h = height.toFloat(); c.drawRect(0f, 0f, w, h, fill(a))
        if (ring) { c.drawRect(22 * d, 0f, 22 * d + w, h, fill(CompareInk.BED)); c.drawRect(22 * d, h / 2, 22 * d + w, h, fill(b)) } else c.drawRect(22 * d, 0f, 22 * d + w, h, fill(b))
        if (missed) { line(CompareInk.PLAN, 1.2f); p.strokeCap = Paint.Cap.BUTT; p.pathEffect = DashPathEffect(floatArrayOf(3 * d, 2 * d), 0f); c.drawRect(45 * d, d, 45 * d + w, h - d, p) }
    }
}

/** Coloured lines with their names, for what is drawn as a line. */
internal class LineKeyView(ctx: Context, private val l: List<Triple<String, Int, Int>>) : RepChart(ctx) {
    companion object { const val SOLID = 0; const val DASH = 1; const val DOT = 2 }
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (20 * d).roundToInt())
    override fun onDraw(c: Canvas) {
        val t = txt(sp = 12f); var need = l.sumOf { (28 * d + t.measureText(it.first)).toDouble() }.toFloat() + (l.size - 1) * 14 * d; while (need > width && t.textSize > 8 * d) { t.textSize -= 0.5f * d; need = l.sumOf { (28 * d + t.measureText(it.first)).toDouble() }.toFloat() + (l.size - 1) * 14 * d }
        var x = 0f
        for ((s, col, k) in l) { line(col, 2f); if (k == DASH) p.pathEffect = DashPathEffect(floatArrayOf(5 * d, 4 * d), 0f) else if (k == DOT) p.pathEffect = DashPathEffect(floatArrayOf(0.5f * d, 4 * d), 0f)
            c.drawLine(x + d, 11 * d, x + 21 * d, 11 * d, p); c.drawText(s, x + 27 * d, 15 * d, t); x += 28 * d + t.measureText(s) + 14 * d }
    }
}

/** Your balance: a coloured wedge for each number on one web whose edge is your best. Dashed yellow = plan or goal, which may go outside. */
internal class BalanceView(ctx: Context, private val names: List<String>, private val colors: List<Int>, private val under: List<String>, private val now: List<Double?>, private val plan: List<Double?>, private val before: List<Double?>?, private val best: List<Double?>) : RepChart(ctx) {
    private val cap = 1.5
    private fun f(v: Double?, k: Int): Float? { val b = best[k]?.takeIf { it > 0 } ?: return null; return v?.let { min(cap, it / b).toFloat() } }
    private val reach = max(1f, names.indices.maxOfOrNull { max(f(plan[it], it) ?: 0f, f(now[it], it) ?: 0f) } ?: 1f)
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (292 * d).roundToInt())
    override fun onDraw(c: Canvas) {
        val n = names.size; val cx = width / 2f; val cy = height / 2f
        // the corners that go outside need their room too
        var r = min(width / 2f - 62 * d, height / 2f - 40 * d)
        for (k in 0 until n) { val e = max(1f, max(f(plan[k], k) ?: 0f, f(now[k], k) ?: 0f)); val a = -PI / 2 + 2 * PI * k / n; val sx = abs(cos(a)).toFloat(); val sy = abs(sin(a)).toFloat()
            if (sx > 0.1f) r = min(r, (width / 2f - 62 * d) / (e * sx)); if (sy > 0.1f) r = min(r, (height / 2f - 40 * d) / (e * sy)) }
        fun pt(k: Int, v: Float): Pair<Float, Float> { val a = -PI / 2 + 2 * PI * k / n; return (cx + cos(a) * r * v).toFloat() to (cy + sin(a) * r * v).toFloat() }
        fun ring(v: (Int) -> Float?) = Path().apply { var on = false; for (k in 0 until n) { val q = v(k) ?: continue; val (x, y) = pt(k, q); if (!on) moveTo(x, y) else lineTo(x, y); on = true }; close() }
        for (g in 1..3) c.drawPath(ring { g / 4f }, line(0xFF333A4C.toInt(), 1f))
        fun v(k: Int) = f(now[k], k) ?: 0f
        for (k in 0 until n) {
            val (x, y) = pt(k, v(k)); val (x0, y0) = pt((k + n - 1) % n, v((k + n - 1) % n)); val (x1, y1) = pt((k + 1) % n, v((k + 1) % n))
            c.drawPath(Path().apply { moveTo(cx, cy); lineTo((x + x0) / 2, (y + y0) / 2); lineTo(x, y); lineTo((x + x1) / 2, (y + y1) / 2); close() }, fill(clear(colors[k], 0.5f)))
            c.drawPath(Path().apply { moveTo((x + x0) / 2, (y + y0) / 2); lineTo(x, y); lineTo((x + x1) / 2, (y + y1) / 2) }, line(colors[k], 2.2f))
        }
        c.drawPath(ring { 1f }, line(CompareInk.BEST, 1.9f))
        before?.let { w -> line(Color.WHITE, 1.9f); p.pathEffect = DashPathEffect(floatArrayOf(0.5f * d, 4 * d), 0f); c.drawPath(ring { f(w[it], it) }, p) }
        if (plan.any { it != null }) { line(CompareInk.PLAN, 1.9f); p.pathEffect = DashPathEffect(floatArrayOf(5 * d, 4 * d), 0f); c.drawPath(ring { f(plan[it], it) }, p); for (k in 0 until n) f(plan[k], k)?.let { val (x, y) = pt(k, it); c.drawCircle(x, y, 2.8f * d, fill(CompareInk.PLAN)) } }
        for (k in 0 until n) {
            val (x, y) = pt(k, v(k)); c.drawCircle(x, y, 4.6f * d, fill(CompareInk.CARD)); c.drawCircle(x, y, 3.6f * d, fill(colors[k]))
            val (lx, ly) = pt(k, max(1f, max(f(plan[k], k) ?: 0f, v(k)))); val a = -PI / 2 + 2 * PI * k / n; val dx = cos(a).toFloat(); val dy = sin(a).toFloat()
            val al = if (abs(dx) < 0.1f) Paint.Align.CENTER else if (dx > 0) Paint.Align.LEFT else Paint.Align.RIGHT
            val px = lx + (if (al == Paint.Align.CENTER) 0f else if (dx > 0) 9 * d else -9 * d); val py = if (dy < -0.9f) ly - 23 * d else if (dy > 0.9f) ly + 18 * d else ly + dy * 9 * d
            c.drawText(names[k], px, py, txt(GymColors.TEXT, 12.5f, al, true)); c.drawText(under[k], px, py + 14 * d, txt(sp = 11.5f, a = al))
        }
    }
}

/** One number of the balance, opened: this period, the plan, the best and the period before, as bars from zero. */
internal class FourBarsView(ctx: Context, private val l: List<Triple<String, Double, Int>>, private val text: (Double) -> String) : RepChart(ctx) {
    private val hi = max(1e-9, l.maxOfOrNull { it.second } ?: 1.0)
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (l.size * 23 * d).roundToInt())
    override fun onDraw(c: Canvas) {
        val n = txt(GymColors.TEXT, 12.5f); val v = txt(GymColors.TEXT, 12.5f, Paint.Align.RIGHT, true); val x0 = l.maxOf { n.measureText(it.first) } + 10 * d; val x1 = width - l.maxOf { v.measureText(text(it.second)) } - 10 * d
        l.forEachIndexed { i, (name, q, col) -> val y = (i * 23 + 11.5f) * d; c.drawText(name, 0f, y + 4.5f * d, n); bar(c, x0, y - 5.5f * d, max(x0 + 2 * d, x0 + (x1 - x0) * (q / hi).toFloat()), y + 5.5f * d, col, 2f); c.drawText(text(q), width.toFloat(), y + 4.5f * d, v) }
    }
}

/**
 * Months you can swipe back through, 12 on screen, the newest at the right. [rows]: one under the other over the same months. A value of
 * null is a dash (nothing to show that month); NaN stays empty (not read yet).
 */
internal class MonthsView(ctx: Context, private val months: List<Report.Span>, private val rows: List<Row>, private val on: Int = -1) : RepChart(ctx) {
    class Row(val title: String?, val color: Int, val v: List<Double?>, val text: (Double) -> String, val full: (Double) -> String, val h: Int = 112)
    /** Where the page is scrolled to: the titles stay at the left edge. */
    var left = 0f
        set(v) { field = v; invalidate() }
    var pick = on
        set(v) { field = v; invalidate() }
    private val headH = 22f; private val feet = 32f
    override fun onMeasure(w: Int, h: Int) { val view = MeasureSpec.getSize(w).takeIf { it > 0 } ?: resources.displayMetrics.widthPixels; setMeasuredDimension(if (months.size <= 12) view else view / 12 * months.size, ((rows.sumOf { it.h + (if (it.title != null) headH.toInt() else 0) } + feet) * d).roundToInt()) }
    private val cw get() = width.toFloat() / months.size
    fun xAt(i: Int) = (i + 0.5f) * cw
    fun indexAt(x: Float) = (x / cw).toInt().coerceIn(0, months.size - 1)
    private fun y(r: Row, top: Float, v: Double): Float { val k = r.v.filterNotNull().filter { !it.isNaN() }; val hi = max(0.0, k.maxOrNull() ?: 1.0); val lo = min(0.0, k.minOrNull() ?: 0.0); val a = top + (if (hi > 0) 16 else 4) * d; val b = top + (r.h - if (lo < 0) 18 else 2) * d; return (b - (v - lo) / max(1e-9, hi - lo) * (b - a)).toFloat() }
    private fun tops(): List<Float> { var t = 0f; return rows.map { r -> t += if (r.title != null) headH * d else 0f; t.also { _ -> t += r.h * d } } }
    fun dots(i: Int): List<Scrubber.Dot> = tops().mapIndexedNotNull { k, t -> rows[k].v[i]?.takeIf { !it.isNaN() }?.let { Scrubber.Dot(y(rows[k], t, it), rows[k].color) } }
    fun words(i: Int): List<Pair<String, Int>> = rows.mapNotNull { r -> r.v[i]?.takeIf { !it.isNaN() }?.let { r.full(it) to r.color } }
    override fun onDraw(c: Canvas) {
        val w = cw; val g = min(3 * d, w * 0.14f); val num = txt(sp = 10.5f, a = Paint.Align.CENTER); val bold = txt(GymColors.TEXT, 11f, Paint.Align.CENTER, true); val foot = height - feet * d
        for ((k, t) in tops().withIndex()) { val r = rows[k]; val zero = y(r, t, 0.0)
            c.drawRect(0f, zero, width.toFloat(), zero + d, fill(0xFF454C60.toInt()))
            for (i in months.indices) { val x = xAt(i); val v = r.v[i]
                if (v == null) { c.drawText("–", x, if (r.v.any { (it ?: 0.0) < 0 }) zero + 13 * d else zero - 5 * d, num); continue }; if (v.isNaN()) continue
                val a = y(r, t, v); bar(c, i * w + g, min(a, zero), (i + 1) * w - g, max(max(a, zero), min(a, zero) + 1.5f * d), if (pick < 0 || pick == i) r.color else CompareInk.dull(r.color, 0.6f))
                c.drawText(r.text(v), x, if (v < 0) a + 12 * d else a - 4 * d, if (i == pick) bold else num) }
            r.title?.let { s -> val ty = t - 7 * d; c.drawCircle(left + 4 * d, ty - 4 * d, 3.5f * d, fill(r.color)); c.drawText(s, left + 13 * d, ty, txt(GymColors.TEXT, 12.5f)) } }
        for ((i, m) in months.withIndex()) { c.drawText(m.letter, xAt(i), foot + 13 * d, if (i == pick) bold else num)
            if (i == 0 || m.from.monthValue == 1) { if (i > 0) { line(0xFF454C60.toInt(), 1f, true); c.drawLine(i * w, 4 * d, i * w, foot + 28 * d, p) }; if (i == 0 && months.drop(1).take(2).any { it.from.monthValue == 1 }) continue
                c.drawText("${m.from.year}", i * w + 3 * d, foot + 27 * d, txt(GymColors.TEXT, 10.5f)) } }
    }

    companion object {
        /** Puts the chart in a page that swipes, with a thin bar for where you are. [keep]: how far from the right end it was left, in px. */
        fun add(ui: GymUi, c: LinearLayout, v: MonthsView, keep: Int, moved: (Int) -> Unit) {
            val s = object : HorizontalScrollView(ui.a) { var placed = false
                override fun onLayout(ch: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(ch, l, t, r, b); if (!placed && v.width > 0) { placed = true; scrollTo((v.width - width - keep).coerceAtLeast(0), 0); v.left = scrollX.toFloat() } } }
            s.isHorizontalScrollBarEnabled = false; s.overScrollMode = View.OVER_SCROLL_NEVER; s.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)); ui.addView(c, s, top = 8)
            if (v.months.size <= 12) return
            val bar = object : View(ui.a) { private val q = Paint(Paint.ANTI_ALIAS_FLAG); override fun onDraw(cv: Canvas) { val all = v.width.toFloat().coerceAtLeast(1f); val h = height.toFloat(); q.color = Rep.LINE; cv.drawRoundRect(RectF(0f, 0f, width.toFloat(), h), h / 2, h / 2, q); q.color = CompareInk.BEFORE; cv.drawRoundRect(RectF(s.scrollX / all * width, 0f, (s.scrollX + s.width) / all * width, h), h / 2, h / 2, q) } }
            ui.addView(c, bar, ui.dp(3), 4)
            s.setOnScrollChangeListener { _, x, _, _, _ -> v.left = x.toFloat(); bar.invalidate(); moved(v.width - s.width - x) }
        }
    }
}

/** The tiles under the balance: a number on its own colour, bright once it is reached. */
internal fun compareTile(ui: GymUi, name: String, value: String, of: String, color: Int, share: Double?, tap: () -> Unit): View {
    val on = (share ?: 0.0) >= 0.995; val bg = if (on) color else CompareInk.dull(color, (0.14 + 0.48 * (share ?: 0.0).coerceIn(0.0, 1.0)).toFloat()); val ink = Rep.ink(bg)
    return LinearLayout(ui.a).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(9), ui.dp(10), ui.dp(9)); background = android.graphics.drawable.GradientDrawable().apply { setColor(bg); cornerRadius = ui.dp(10).toFloat() }
        ui.text(this, if (on) "$name ✓" else name, 13f, ink); ui.text(this, Ui.smallKm(value), 20f, ink, bold = true); ui.text(this, of, 12f, ink); setOnClickListener { tap() } }
}

/** "swatches  Runs ......... 19 full · 3 short". */
internal fun swatchRow(ui: GymUi, c: LinearLayout, s: SwatchView, name: String, value: String) {
    val r = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(8), 0, 0) }
    r.addView(s); r.addView(TextView(ui.a).apply { text = name; textSize = 13.5f; setTextColor(GymColors.TEXT); setPadding(ui.dp(6), 0, ui.dp(6), 0) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    r.addView(TextView(ui.a).apply { text = value; textSize = 13.5f; setTextColor(GymColors.TEXT); typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL); gravity = Gravity.END }); c.addView(r)
}
