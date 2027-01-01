package dev.subt.trainingwidget

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import java.time.LocalDate
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** A chart of the reports: density, paints and a tap with its place. */
internal abstract class RepChart(ctx: Context) : View(ctx) {
    protected val d = resources.displayMetrics.density
    protected val p = Paint(Paint.ANTI_ALIAS_FLAG)
    protected fun txt(color: Int = GymColors.DIM, sp: Float = 11f, a: Paint.Align = Paint.Align.LEFT, bold: Boolean = false) = Rep.paint(color, sp, d, a, bold)
    protected fun fill(c: Int) = p.apply { shader = null; pathEffect = null; style = Paint.Style.FILL; color = c }
    protected fun line(c: Int, w: Float, dash: Boolean = false) = p.apply { shader = null; style = Paint.Style.STROKE; color = c; strokeWidth = w * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; pathEffect = if (dash) DashPathEffect(floatArrayOf(4 * d, 4 * d), 0f) else null }
    protected fun bar(c: Canvas, l: Float, t: Float, r: Float, b: Float, col: Int, rad: Float = 3f) { val q = min(rad * d, min(r - l, b - t) / 2); c.drawRoundRect(RectF(l, t, r, b), q, q, fill(col)) }
    protected fun clear(c: Int, a: Float) = (c and 0xFFFFFF) or ((a * 255).roundToInt() shl 24)
    /** Where you tapped; [onTap] gets the place. */
    var onTap: ((Float, Float) -> Unit)? = null
        set(v) { field = v; isClickable = v != null }
    private var dx = 0f; private var dy = 0f
    override fun onTouchEvent(e: MotionEvent): Boolean { if (e.actionMasked == MotionEvent.ACTION_DOWN) { dx = e.x; dy = e.y }; return super.onTouchEvent(e) }
    override fun performClick(): Boolean { super.performClick(); onTap?.let { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); it(dx, dy) }; return true }
}

/** The whole month in one picture: one slice a day, clockwise from the top. */
internal class WheelView(ctx: Context, private val l: List<Report.Day>, private val n: Int, private val big: String, private val small: String) : RepChart(ctx) {
    private val load = max(1, l.maxOfOrNull { it.runLoad } ?: 1); private val steps = max(1, l.maxOfOrNull { it.steps ?: 0 } ?: 1); private val sleep = max(1, l.maxOfOrNull { it.sleep ?: 0 } ?: 1)
    override fun onMeasure(w: Int, h: Int) { val x = getDefaultSize(0, w); setMeasuredDimension(x, min(x, (340 * d).roundToInt())) }
    private val r get() = min(width, height) / 2f
    fun at(x: Float, y: Float): Int? { val a = (Math.toDegrees(atan2((x - width / 2f).toDouble(), (height / 2f - y).toDouble())) + 360) % 360; val k = (a / 360 * n).toInt(); return k.takeIf { hypot(x - width / 2f, y - height / 2f) in r * 0.25f..r && it < l.size } }
    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f; val sw = 360f / n
        fun arc(k: Int, r0: Float, r1: Float, col: Int) { line(col, 1f); p.strokeCap = Paint.Cap.BUTT; p.strokeWidth = r1 - r0; val m = (r0 + r1) / 2; c.drawArc(RectF(cx - m, cy - m, cx + m, cy + m), -90 + k * sw + 0.6f, sw - 1.2f, false, p) }
        val out = r - 15 * d; val base = r * 0.55f
        for (k in 0 until n) {
            val x = l.getOrNull(k)
            arc(k, r * 0.34f, r * 0.42f, if (x?.sleep != null) Rep.mix(Rep.EMPTY, Report.SLEEP, (x.sleep / sleep.toFloat()).let { it * it }) else 0xFF1C2130.toInt())
            arc(k, r * 0.44f, r * 0.52f, if (x?.steps != null) Rep.mix(Rep.EMPTY, Report.STEPS, x.steps / steps.toFloat()) else 0xFF1C2130.toInt())
            arc(k, base, base + 1.5f * d, Rep.LINE)
            if (x != null && x.runLoad > 0) arc(k, base, base + max(4 * d, (out - base) * x.runLoad / load), if (x.hard) Report.SUBT else Report.RUN)
            val a = Math.toRadians((-90 + (k + 0.5f) * sw).toDouble())
            if (x != null && x.gym > 0) c.drawCircle(cx + (cos(a) * (base + 7 * d)).toFloat(), cy + (sin(a) * (base + 7 * d)).toFloat(), 3.2f * d, fill(Report.GYM))
            if (k == 0 || (k + 1) % 5 == 0) c.drawText("${k + 1}", cx + (cos(a) * (r - 6 * d)).toFloat(), cy + (sin(a) * (r - 6 * d)).toFloat() + 4 * d, txt(a = Paint.Align.CENTER))
        }
        c.drawText(big, cx, cy + 2 * d, txt(GymColors.TEXT, 20f, Paint.Align.CENTER, true)); c.drawText(small, cx, cy + 18 * d, txt(sp = 12f, a = Paint.Align.CENTER))
    }
}

/** Spider with a coloured wedge for each corner; [was] is the dashed line. Shares from 0 to 1. */
internal class SpiderView(ctx: Context, private val names: List<String>, private val colors: List<Int>, private val now: List<Double?>, private val was: List<Double?>?, private val under: List<String>) : RepChart(ctx) {
    override fun onMeasure(w: Int, h: Int) { val x = getDefaultSize(0, w); setMeasuredDimension(x, min(x, (330 * d).roundToInt())) }
    override fun onDraw(c: Canvas) {
        val n = names.size; val cx = width / 2f; val cy = height / 2f; val r = min(width / 2f - 64 * d, height / 2f - 34 * d)
        fun pt(k: Int, v: Float): Pair<Float, Float> { val a = -PI / 2 + 2 * PI * k / n; return (cx + cos(a) * r * v).toFloat() to (cy + sin(a) * r * v).toFloat() }
        fun ring(v: (Int) -> Float) = Path().apply { for (k in 0 until n) { val (x, y) = pt(k, v(k)); if (k == 0) moveTo(x, y) else lineTo(x, y) }; close() }
        for (g in 1..4) c.drawPath(ring { g / 4f }, line(Rep.LINE, 1f))
        for (k in 0 until n) { val (x, y) = pt(k, 1f); c.drawLine(cx, cy, x, y, line(Rep.LINE, 1f)) }
        fun v(k: Int) = (now[k] ?: 0.0).toFloat().coerceIn(0f, 1f)
        for (k in 0 until n) { // half the wedge to each neighbour, in the corner's own colour
            val (x, y) = pt(k, v(k)); val (x0, y0) = pt((k + n - 1) % n, v((k + n - 1) % n)); val (x1, y1) = pt((k + 1) % n, v((k + 1) % n))
            c.drawPath(Path().apply { moveTo(cx, cy); lineTo((x + x0) / 2, (y + y0) / 2); lineTo(x, y); lineTo((x + x1) / 2, (y + y1) / 2); close() }, fill(clear(colors[k], 0.5f)))
            c.drawPath(Path().apply { moveTo((x + x0) / 2, (y + y0) / 2); lineTo(x, y); lineTo((x + x1) / 2, (y + y1) / 2) }, line(colors[k], 2.2f))
        }
        was?.let { w -> c.drawPath(ring { (w[it] ?: 0.0).toFloat().coerceIn(0f, 1f) }, line(0xFFE8EAF0.toInt(), 1.6f, true)) }
        for (k in 0 until n) {
            val (x, y) = pt(k, v(k)); c.drawCircle(x, y, 4.5f * d, fill(0xFF232836.toInt())); c.drawCircle(x, y, 3.5f * d, fill(colors[k]))
            val (lx, ly) = pt(k, 1f); val dx = lx - cx; val al = if (abs(dx) < 4 * d) Paint.Align.CENTER else if (dx > 0) Paint.Align.LEFT else Paint.Align.RIGHT
            val px = lx + (if (al == Paint.Align.CENTER) 0f else if (dx > 0) 8 * d else -8 * d); val py = if (ly < cy - r * 0.9f) ly - 20 * d else if (ly > cy + r * 0.9f) ly + 16 * d else ly
            c.drawText(names[k], px, py, txt(GymColors.TEXT, 12.5f, al, true)); c.drawText(under[k], px, py + 14 * d, txt(sp = 11.5f, a = al))
        }
    }
}

/** One total: coloured edge, the number, what it was and the 12 months behind it. */
internal class TileView(ctx: Context, private val name: String, private val value: String, private val was: String?, private val color: Int, private val hist: List<Double?>) : RepChart(ctx) {
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (112 * d).roundToInt())
    override fun onDraw(c: Canvas) {
        bar(c, 0f, 0f, width.toFloat(), height.toFloat(), 0xFF1B2030.toInt(), 10f); bar(c, 0f, 8 * d, 3.5f * d, height - 8 * d, color, 2f)
        c.drawText(name, 13 * d, 20 * d, txt(sp = 12f)); val v = txt(GymColors.TEXT, 21f, bold = true); c.drawText(value, 13 * d, 44 * d, v)
        was?.let { c.drawText(it, 13 * d, 60 * d, txt(sp = 11.5f)) }
        val x = hist.withIndex().filter { it.value != null }; if (x.size < 2) return
        val lo = x.minOf { it.value!! }; val hi = x.maxOf { it.value!! }; val t = 70 * d; val b = height - 10 * d; val l = 13 * d; val w = width - 26 * d
        fun px(i: Int) = l + w * i / (hist.size - 1)
        fun py(q: Double) = (b - (if (hi > lo) (q - lo) / (hi - lo) else 0.5) * (b - t - 4 * d)).toFloat()
        val path = Path(); x.forEachIndexed { k, i -> if (k == 0) path.moveTo(px(i.index), py(i.value!!)) else path.lineTo(px(i.index), py(i.value!!)) }
        val area = Path(path).apply { lineTo(px(x.last().index), b + 4 * d); lineTo(px(x.first().index), b + 4 * d); close() }
        p.style = Paint.Style.FILL; p.pathEffect = null; p.color = color; p.shader = LinearGradient(0f, t, 0f, b + 4 * d, clear(color, 0.35f), clear(color, 0.02f), Shader.TileMode.CLAMP); c.drawPath(area, p)
        c.drawPath(path, line(color, 1.8f)); c.drawCircle(px(x.last().index), py(x.last().value!!), 3.2f * d, fill(color))
    }
}

/** Runs, sleep, steps, gym and Fitness over the same days, one under the other. */
internal class StripsView(ctx: Context, private val l: List<Report.Day>, private val mark: Triple<Int, Int, String>?) : RepChart(ctx) {
    private val left = 50 * d
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (292 * d).roundToInt())
    private fun w() = (width - left) / l.size
    fun xAt(i: Int) = left + (i + 0.5f) * w(); fun indexAt(x: Float) = ((x - left) / w()).toInt().coerceIn(0, l.size - 1)
    override fun onDraw(c: Canvas) {
        val w = w(); val g = min(2 * d, w * 0.15f)
        mark?.let { (a, b, t) -> c.drawRect(left + a * w, 14 * d, left + (b + 1) * w, height - 18 * d, fill(0xFF2B3144.toInt())); val q = txt(GymColors.TEXT, 11f, Paint.Align.CENTER); val m = q.measureText(t) / 2; c.drawText(t, (left + (a + b + 1) / 2f * w).coerceIn(left + m, width - m), 10 * d, q) }
        fun strip(top: Float, h: Float, name: String, v: (Report.Day) -> Double?, col: (Report.Day) -> Int) {
            val hi = l.maxOfOrNull { v(it) ?: 0.0 }?.takeIf { it > 0 } ?: 1.0; val b = (top + h) * d
            c.drawText(name, 0f, b - 3 * d, txt(sp = 12f)); c.drawRect(left, b, width.toFloat(), b + d, fill(Rep.LINE))
            l.forEachIndexed { i, x -> v(x)?.takeIf { it > 0 }?.let { q -> bar(c, left + i * w + g, b - (q / hi * h * d).toFloat(), left + (i + 1) * w - g, b, col(x), 2f) } }
        }
        strip(18f, 52f, "Runs", { it.runLoad.toDouble() }) { if (it.hard) Report.SUBT else Report.RUN }
        strip(80f, 38f, "Sleep", { it.sleep?.toDouble() }) { Report.SLEEP }
        strip(128f, 38f, "Steps", { it.steps?.toDouble() }) { Report.STEPS }
        c.drawText("Gym", 0f, 187 * d, txt(sp = 12f)); l.forEachIndexed { i, x -> if (x.gym > 0) c.drawCircle(xAt(i), 183 * d, min(4 * d, w * 0.42f), fill(Report.GYM)) }
        val f = l.withIndex().filter { it.value.ctl != null }; c.drawText("Fitness", 0f, 240 * d, txt(sp = 12f))
        if (f.size > 1) { val lo = f.minOf { it.value.ctl!! }; val hi = max(lo + 1, f.maxOf { it.value.ctl!! }); val t = 214 * d; val b = 262 * d; fun y(v: Double) = (b - (v - lo) / (hi - lo) * (b - t)).toFloat()
            val q = Path(); f.forEachIndexed { k, i -> if (k == 0) q.moveTo(xAt(i.index), y(i.value.ctl!!)) else q.lineTo(xAt(i.index), y(i.value.ctl!!)) }; c.drawPath(q, line(Report.CTL, 2.4f))
            val top = f.maxByOrNull { it.value.ctl!! }!!; for (i in listOf(top, f.last()).distinctBy { it.index }) { c.drawCircle(xAt(i.index), y(i.value.ctl!!), 3.5f * d, fill(Report.CTL))
                c.drawText(Report.n(i.value.ctl!!), xAt(i.index).coerceAtMost(width - 8 * d), y(i.value.ctl!!) - 7 * d, txt(GymColors.TEXT, 12f, Paint.Align.CENTER, true)) } }
        val lab = if (l.size > 45) l.indices.filter { l[it].date.dayOfMonth == 1 } else l.indices.filter { it % 7 == 0 }
        for (i in lab) c.drawText(if (l.size > 45) Report.dm(l[i].date).drop(2) else "${l[i].date.dayOfMonth}", xAt(i), height - 4 * d, txt(a = Paint.Align.CENTER))
    }
}

/** Left is less, right is more, from a middle line. */
internal class DivergeView(ctx: Context, private val rows: List<Row>) : RepChart(ctx) {
    class Row(val name: String, val color: Int, val now: String, val from: String, val pct: Double)
    private val most = max(0.1, rows.maxOfOrNull { min(1.0, abs(it.pct)) } ?: 0.1)
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (rows.size * 42 * d).roundToInt())
    override fun onDraw(c: Canvas) {
        val m = width / 2f; val half = width / 2f - 46 * d
        rows.forEachIndexed { i, r -> val y = i * 42 * d
            c.drawText(r.name, 0f, y + 13 * d, txt(GymColors.TEXT, 13f)); val a = txt(sp = 12f, a = Paint.Align.RIGHT); val s = " from ${r.from}"; c.drawText(s, width.toFloat(), y + 13 * d, a); c.drawText(r.now, width - a.measureText(s), y + 13 * d, txt(GymColors.TEXT, 13f, Paint.Align.RIGHT, true))
            bar(c, 0f, y + 20 * d, width.toFloat(), y + 32 * d, 0xFF1C2130.toInt(), 3f)
            val e = m + (r.pct.coerceIn(-1.0, 1.0) / most * half).toFloat(); if (abs(e - m) > 0.5f) bar(c, min(m, e), y + 20 * d, max(m, e), y + 32 * d, r.color, 3f)
            val t = if (r.pct.isInfinite()) "from none" else (if (r.pct > 0.004) "+" else if (r.pct < -0.004) "−" else "") + "${(abs(r.pct) * 100).roundToInt()}%"; c.drawText(t, if (r.pct < 0) min(m, e) - 5 * d else max(m, e) + 5 * d, y + 30 * d, txt(GymColors.TEXT, 11f, if (r.pct < 0) Paint.Align.RIGHT else Paint.Align.LEFT))
            c.drawRect(m - 0.8f * d, y + 17 * d, m + 0.8f * d, y + 35 * d, fill(0xFFE8EAF0.toInt())) }
    }
}

/** Weekly miles, stacked: easy, SubT and test days, long runs. */
internal class StackView(ctx: Context, private val l: List<Report.Week>) : RepChart(ctx) {
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (176 * d).roundToInt())
    fun xAt(i: Int) = (i + 0.5f) * width / l.size; fun indexAt(x: Float) = (x / width * l.size).toInt().coerceIn(0, l.size - 1)
    override fun onDraw(c: Canvas) {
        val w = width.toFloat() / l.size; val hi = max(1.0, l.maxOfOrNull { it.all } ?: 1.0); val b = height - 20 * d; val t = 18 * d; val g = min(3 * d, w * 0.16f)
        l.forEachIndexed { i, x -> var y = b
            for ((v, col) in listOf(x.easy to Report.RUN, x.hard to Report.SUBT, x.long to Report.LONG)) if (v > 0) { val h = (v / hi * (b - t)).toFloat(); bar(c, i * w + g, y - h, (i + 1) * w - g, y - min(1.5f * d, h / 3), col, 2.5f); y -= h }
            if (l.size <= 14 || i % 2 == 0) c.drawText(Report.n(x.all), xAt(i), y - 4 * d, txt(GymColors.TEXT, if (l.size > 14) 9f else 11f, Paint.Align.CENTER))
            val k = if (l.size > 14) 5 else 3; if (i % k == 0) { val q = txt(a = Paint.Align.CENTER); val s = Report.dm(x.from); c.drawText(s, xAt(i).coerceIn(q.measureText(s) / 2, width - q.measureText(s) / 2), height - 5 * d, q) } }
        c.drawRect(0f, b, width.toFloat(), b + d, fill(Rep.LINE))
    }
}

/** What went up, what went down: each line starts at 0 and ends at its change. */
internal class SlopeView(ctx: Context, private val rows: List<Triple<String, Int, Double>>, private val a: String, private val b: String) : RepChart(ctx) {
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (max(190, rows.size * 26 + 40) * d).roundToInt())
    override fun onDraw(c: Canvas) {
        val cap = 0.8; val v = rows.map { it.third.coerceIn(-cap, cap) }; val hi = max(0.05, v.maxOrNull() ?: 0.0); val lo = min(-0.05, v.minOrNull() ?: 0.0); val t = 30 * d; val bt = height - 12 * d; val x0 = 34 * d; val x1 = width - 128 * d
        fun y(q: Double) = (bt - (q - lo) / (hi - lo) * (bt - t)).toFloat()
        c.drawText(a, 0f, 12 * d, txt(sp = 12f)); c.drawText(b, x1, 12 * d, txt(sp = 12f, a = Paint.Align.CENTER)); c.drawLine(x0, y(0.0), x1, y(0.0), line(Rep.LINE, 1f, true)); c.drawText("same", 0f, y(0.0) + 4 * d, txt())
        // labels pushed apart so none sit on another
        val o = rows.indices.sortedByDescending { v[it] }; val ys = FloatArray(rows.size); var last = -1e9f; for (i in o) { ys[i] = max(y(v[i]), last + 17 * d); last = ys[i] }; val over = last - (height - 6 * d); if (over > 0) { var nx = height - 6 * d; for (i in o.reversed()) { ys[i] = min(ys[i], nx); nx = ys[i] - 17 * d } }
        for (i in rows.indices) { c.drawLine(x0, y(0.0), x1, y(v[i]), line(rows[i].second, 2.4f)); c.drawCircle(x1, y(v[i]), 4 * d, fill(rows[i].second)); c.drawLine(x1 + 6 * d, y(v[i]), x1 + 14 * d, ys[i], line(Rep.LINE, 1f))
            val s = if (abs(rows[i].third) < 0.005) "same" else (if (rows[i].third >= 0) "+" else "−") + "${(abs(rows[i].third) * 100).roundToInt()}%"; val q = txt(GymColors.TEXT, 12f); c.drawText(rows[i].first, x1 + 18 * d, ys[i] + 4 * d, q); c.drawText(s, width.toFloat(), ys[i] + 4 * d, txt(GymColors.TEXT, 12f, Paint.Align.RIGHT, true)) }
    }
}

/** Bars from the left with a name over each; [mark] is the white line. */
internal class HBarsView(ctx: Context, private val rows: List<Row>, private val max: Double? = null) : RepChart(ctx) {
    class Row(val name: String, val sub: String?, val right: String, val was: String?, val v: Double, val mark: Double?, val color: Int, val pale: Boolean = false)
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (rows.size * 40 * d).roundToInt())
    fun at(y: Float) = (y / (40 * d)).toInt().coerceIn(0, rows.size - 1)
    override fun onDraw(c: Canvas) {
        val hi = max ?: max(1e-9, rows.maxOf { max(it.v, it.mark ?: 0.0) })
        rows.forEachIndexed { i, r -> val y = i * 40 * d; val n = txt(GymColors.TEXT, 13f); c.drawText(r.name, 0f, y + 13 * d, n); r.sub?.let { c.drawText(" $it", n.measureText(r.name), y + 13 * d, txt(sp = 12.5f)) }
            val q = txt(sp = 12f, a = Paint.Align.RIGHT); var x = width.toFloat(); r.was?.let { c.drawText(" $it", x, y + 13 * d, q); x -= q.measureText(" $it") }; c.drawText(r.right, x, y + 13 * d, txt(GymColors.TEXT, 13f, Paint.Align.RIGHT, true))
            bar(c, 0f, y + 20 * d, width.toFloat(), y + 31 * d, 0xFF1C2130.toInt(), 3f); val e = (r.v / hi * width).toFloat().coerceIn(0f, width.toFloat()); if (e > 0) bar(c, 0f, y + 20 * d, max(e, 3 * d), y + 31 * d, if (r.pale) Rep.mix(0xFF1C2130.toInt(), r.color, 0.5f) else r.color, 3f)
            r.mark?.let { m -> val k = (m / hi * width).toFloat().coerceIn(1.2f * d, width - 1.2f * d); c.drawRect(k - 1.2f * d, y + 17 * d, k + 1.2f * d, y + 34 * d, fill(0xFFFFFFFF.toInt())) } }
    }
}

/** A month of days as rings in parts; a full ring = every goal. [parts]: colours reached that day, null = not. */
internal class DayRingsView(ctx: Context, private val from: LocalDate, private val n: Int, private val parts: (Int) -> List<Int?>, private val solid: Boolean = false) : RepChart(ctx) {
    private val lead = from.dayOfWeek.value - 1; private val rows = (lead + n + 6) / 7
    private val cell get() = width / 7f
    override fun onMeasure(w: Int, h: Int) { val x = getDefaultSize(0, w); setMeasuredDimension(x, (18 * d + rows * min(x / 7f, 50 * d)).roundToInt()) }
    private val rh get() = (height - 18 * d) / rows
    fun at(x: Float, y: Float): Int? = (((y - 18 * d) / rh).toInt() * 7 + (x / cell).toInt() - lead).takeIf { y > 18 * d && it in 0 until n }
    override fun onDraw(c: Canvas) {
        for ((i, s) in "MTWTFSS".withIndex()) c.drawText("$s", (i + 0.5f) * cell, 11 * d, txt(a = Paint.Align.CENTER))
        for (k in 0 until n) { val x = ((k + lead) % 7 + 0.5f) * cell; val y = 18 * d + ((k + lead) / 7 + 0.5f) * rh; val r = min(cell, rh) / 2 - 4 * d; val q = parts(k)
            if (solid) { q.getOrNull(0)?.let { c.drawCircle(x, y, r, fill(it)) } ?: c.drawCircle(x, y, r, fill(0xFF1C2130.toInt())); q.getOrNull(1)?.let { c.drawCircle(x + r * 0.75f, y - r * 0.75f, 4.5f * d, fill(0xFF232836.toInt())); c.drawCircle(x + r * 0.75f, y - r * 0.75f, 3.5f * d, fill(it)) } }
            else { val sw = 360f / q.size; q.forEachIndexed { i, col -> line(col ?: 0xFF353B4D.toInt(), 4f); p.strokeCap = Paint.Cap.BUTT; c.drawArc(RectF(x - r, y - r, x + r, y + r), -90 + i * sw + 6, sw - 12, false, p) } }
            c.drawText("${k + 1}", x, y + 4.5f * d, txt(if (solid && q.getOrNull(0) != null) Rep.ink(q[0]!!) else GymColors.TEXT, 13f, Paint.Align.CENTER)) }
    }
}

/** Days in a row over a year: every stretch a block, the longest one bright with its length. */
internal class StreakBar(ctx: Context, private val from: LocalDate, private val to: LocalDate, val runs: List<Report.Streak>, private val color: Int) : RepChart(ctx) {
    private val n = Report.Streak(from, to).n
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (44 * d).roundToInt())
    private fun x(t: LocalDate) = (t.toEpochDay() - from.toEpochDay()) * width.toFloat() / n
    fun at(px: Float): Report.Streak? { val t = from.plusDays((px / width * n).toLong()); return runs.minByOrNull { r -> if (t in r.from..r.to) 0L else min(abs(r.from.toEpochDay() - t.toEpochDay()), abs(r.to.toEpochDay() - t.toEpochDay())) } }
    override fun onDraw(c: Canvas) {
        bar(c, 0f, 0f, width.toFloat(), 24 * d, 0xFF1C2130.toInt(), 3f); val best = runs.maxByOrNull { it.n }; val hi = best?.n ?: 1
        for (r in runs) { val a = x(r.from); val b = x(r.to.plusDays(1)) - 0.8f * d; bar(c, a, 1 * d, max(b, a + d), 23 * d, if (r == best) color else Rep.mix(0xFF1C2130.toInt(), color, 0.25f + 0.45f * r.n / hi), 2f)
            val q = txt(Rep.ink(color), 12f, Paint.Align.CENTER, true); if (r == best && q.measureText("${r.n}") < b - a) c.drawText("${r.n}", (a + b) / 2, 16 * d, q) }
        var m = from.withDayOfMonth(1); if (m < from) m = m.plusMonths(1); while (m <= to) { val e = minOf(to, m.plusMonths(1)); c.drawText(Report.Span(Report.Kind.MONTH, m).letter, (x(m) + x(e)) / 2, 39 * d, txt(a = Paint.Align.CENTER)); m = m.plusMonths(1) }
    }
}

/** SubT sessions of one rep length: the grey box is that day's target, the dot your average watts. */
internal class TargetView(ctx: Context, private val l: List<Report.Session>, private val from: LocalDate, private val to: LocalDate) : RepChart(ctx) {
    private val lo = l.minOf { min(it.lo, it.watts) } - 6; private val hi = l.maxOf { max(it.hi, it.watts) } + 6; private val left = 34 * d
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (150 * d).roundToInt())
    fun x(t: LocalDate) = left + 6 * d + (t.toEpochDay() - from.toEpochDay()).toFloat() / max(1, to.toEpochDay() - from.toEpochDay()) * (width - left - 12 * d)
    fun y(w: Double) = ((height - 20 * d) - (w - lo) / (hi - lo) * (height - 28 * d)).toFloat()
    fun at(px: Float) = l.minByOrNull { abs(x(it.date) - px) }!!
    override fun onDraw(c: Canvas) {
        val step = if (hi - lo > 60) 20 else 10; var g = (Math.ceil(lo / step) * step).toInt(); while (g < hi) { c.drawLine(left, y(g.toDouble()), width.toFloat(), y(g.toDouble()), line(Rep.LINE, 1f)); c.drawText("$g", 0f, y(g.toDouble()) + 4 * d, txt()); g += step }
        val w = ((width - left) / max(12f, l.size * 1.9f)).coerceIn(3 * d, 9 * d)
        for (s in l) bar(c, x(s.date) - w / 2, y(s.hi), x(s.date) + w / 2, y(s.lo), 0xFF5A6278.toInt(), 2f)
        for (s in l) { val e = if (s.watts > s.hi) s.hi else if (s.watts < s.lo) s.lo else s.watts; if (e != s.watts) c.drawLine(x(s.date), y(s.watts), x(s.date), y(e), line(Report.SUBT, 1.4f)); c.drawCircle(x(s.date), y(s.watts), 4 * d, fill(0xFF232836.toInt())); c.drawCircle(x(s.date), y(s.watts), 3f * d, fill(Report.SUBT)) }
        var m = from.withDayOfMonth(1); while (m <= to) { val k = Report.Span(Report.Kind.MONTH, m); val a = x(maxOf(m, from)); val b = x(minOf(k.to, to)); c.drawText(if (to.toEpochDay() - from.toEpochDay() > 200) k.letter else k.mon, (a + b) / 2, height - 4 * d, txt(a = Paint.Align.CENTER)); m = m.plusMonths(1) }
    }
}

/** Which goals, which days: one square a day, filled when met. */
internal class GoalGridView(ctx: Context, private val names: List<Pair<String, Int>>, private val n: Int, private val met: (Int, Int) -> Boolean?, private val days: Boolean = true) : RepChart(ctx) {
    private val left = 78 * d; private val right = 28 * d
    private fun w() = (width - left - right) / n
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), ((names.size * 22 + 18) * d).roundToInt())
    fun at(x: Float) = ((x - left) / w()).toInt().takeIf { x >= left && it in 0 until n }
    override fun onDraw(c: Canvas) {
        val w = w(); val g = min(1.2f * d, w * 0.12f)
        names.forEachIndexed { r, (nm, col) -> val y = r * 22 * d; c.drawText(nm, 0f, y + 14 * d, txt(GymColors.TEXT, 12.5f)); var k = 0
            for (i in 0 until n) { val m = met(r, i); if (m == true) k++; bar(c, left + i * w + g, y + 1 * d, left + (i + 1) * w - g, y + 18 * d, if (m == true) col else if (m == false) 0xFF2A3042.toInt() else 0xFF1C2130.toInt(), 2f) }
            c.drawText("$k", width.toFloat(), y + 14 * d, txt(GymColors.TEXT, 12.5f, Paint.Align.RIGHT)) }
        if (days) for (i in 0 until n step max(7, n / 5)) c.drawText("${i + 1}", left + (i + 0.5f) * w, height - 3 * d, txt(a = Paint.Align.CENTER))
    }
}

/** Calories a day; pale bars are guesses, the dashed line is what you burn. */
internal class KcalView(ctx: Context, private val v: List<Triple<Double?, Boolean, Double?>>, private val labels: List<Pair<Int, String>>) : RepChart(ctx) {
    private val left = 28 * d; private val hi = max(1000.0, v.maxOfOrNull { max(it.first ?: 0.0, it.third ?: 0.0) } ?: 0.0) * 1.05
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (170 * d).roundToInt())
    private fun w() = (width - left) / v.size
    fun xAt(i: Int) = left + (i + 0.5f) * w(); fun indexAt(x: Float) = ((x - left) / w()).toInt().coerceIn(0, v.size - 1); fun y(q: Double) = ((height - 20 * d) * (1 - q / hi)).toFloat() + 4 * d * (q / hi).toFloat()
    override fun onDraw(c: Canvas) {
        val w = w(); val g = min(1.5f * d, w * 0.14f); var k = 1000; while (k < hi) { c.drawLine(left, y(k.toDouble()), width.toFloat(), y(k.toDouble()), line(Rep.LINE, 1f)); c.drawText("${k / 1000}k", 0f, y(k.toDouble()) + 4 * d, txt()); k += 1000 }
        v.forEachIndexed { i, x -> x.first?.let { bar(c, left + i * w + g, y(it), left + (i + 1) * w - g, y(0.0), if (x.second) Rep.mix(0xFF232836.toInt(), Report.FOOD, 0.45f) else Report.FOOD, 2f) } }
        val q = Path(); var on = false; v.forEachIndexed { i, x -> x.third?.let { if (!on) q.moveTo(left + i * w, y(it)); on = true; q.lineTo(left + (i + 1) * w, y(it)) } }; if (on) c.drawPath(q, line(0xFFFFFFFF.toInt(), 1.6f, true))
        for ((i, s) in labels) { val p = txt(a = Paint.Align.CENTER); c.drawText(s, xAt(i).coerceAtMost(width - p.measureText(s) / 2), height - 4 * d, p) }
    }
}

/** Weight: white dots are weigh-ins, the line Cadence's trend (dashed where it is an estimate) inside its range. */
internal class WeightView(ctx: Context, private val line: List<P>, private val ins: List<Pair<LocalDate, Double>>, private val from: LocalDate, private val to: LocalDate) : RepChart(ctx) {
    class P(val date: LocalDate, val kg: Double, val guess: Boolean, val pm: Double?)
    private val lo = (line.map { it.kg - (it.pm ?: 0.0) } + ins.map { it.second }).min() - 0.3; private val hi = (line.map { it.kg + (it.pm ?: 0.0) } + ins.map { it.second }).max() + 0.3; private val left = 32 * d
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (180 * d).roundToInt())
    fun x(t: LocalDate) = left + 6 * d + (t.toEpochDay() - from.toEpochDay()).toFloat() / max(1, to.toEpochDay() - from.toEpochDay()) * (width - left - 14 * d); fun y(k: Double) = (6 * d + (hi - k) / (hi - lo) * (height - 30 * d)).toFloat()
    fun at(px: Float) = line.minByOrNull { abs(x(it.date) - px) }
    override fun onDraw(c: Canvas) {
        val step = if (hi - lo > 6) 2 else 1; var g = Math.ceil(lo).toInt(); while (g <= hi) { if (g % step == 0) { c.drawLine(left, y(g.toDouble()), width.toFloat(), y(g.toDouble()), line(Rep.LINE, 1f)); c.drawText("$g", 0f, y(g.toDouble()) + 4 * d, txt()) }; g++ }
        val b = line.filter { it.pm != null }; if (b.size > 1) c.drawPath(Path().apply { b.forEachIndexed { i, q -> val yy = y(q.kg + q.pm!!); if (i == 0) moveTo(x(q.date), yy) else lineTo(x(q.date), yy) }; b.reversed().forEach { lineTo(x(it.date), y(it.kg - it.pm!!)) }; close() }, fill(clear(Report.WEIGHT, 0.2f)))
        else b.forEach { q -> c.drawLine(x(q.date), y(q.kg + q.pm!!), x(q.date), y(q.kg - q.pm), line(clear(Report.WEIGHT, 0.6f), 5f)) }
        line.zipWithNext().forEach { (a, z) -> c.drawLine(x(a.date), y(a.kg), x(z.date), y(z.kg), line(Report.WEIGHT, 2.4f, z.guess)) }
        for ((t, k) in ins) { c.drawCircle(x(t), y(k), 4.5f * d, fill(0xFF232836.toInt())); c.drawCircle(x(t), y(k), 3.5f * d, fill(0xFFFFFFFF.toInt())) }
        for ((i, t) in listOf(from, from.plusDays((to.toEpochDay() - from.toEpochDay()) / 2), to).withIndex()) c.drawText(Report.dm(t), if (i == 0) left else if (i == 1) x(t) else width.toFloat(), height - 4 * d, txt(a = listOf(Paint.Align.LEFT, Paint.Align.CENTER, Paint.Align.RIGHT)[i]))
    }
}

/** Where you walked: a circle at each town, as big as its miles, in the order of the trip. Towns only. */
internal class TownsView(ctx: Context, private val l: List<T>) : RepChart(ctx) {
    class T(val name: String, val lat: Double, val lon: Double, val miles: Double)
    override fun onMeasure(w: Int, h: Int) { val x = getDefaultSize(0, w); setMeasuredDimension(x, (min(x / d, 340f) * d).roundToInt()) }
    override fun onDraw(c: Canvas) {
        bar(c, 0f, 0f, width.toFloat(), height.toFloat(), 0xFF1B2030.toInt(), 10f)
        val k = cos(Math.toRadians(l.map { it.lat }.average())); val x0 = l.minOf { it.lon * k }; val x1 = l.maxOf { it.lon * k }; val y0 = l.minOf { it.lat }; val y1 = l.maxOf { it.lat }
        val s = min((width - 150 * d) / max(0.05, x1 - x0), (height - 60 * d) / max(0.05, y1 - y0)); val ox = 40 * d + ((width - 150 * d) - (x1 - x0) * s) / 2; val oy = (height - (y1 - y0) * s) / 2
        fun px(t: T) = (ox + (t.lon * k - x0) * s).toFloat()
        fun py(t: T) = (oy + (y1 - t.lat) * s).toFloat()
        l.zipWithNext().forEach { (a, b) -> c.drawLine(px(a), py(a), px(b), py(b), line(Report.WEIGHT, 1.4f, true)) }
        val hi = max(0.1, l.maxOf { it.miles }); val put = ArrayList<RectF>()
        for (t in l) { val r = (4 + 12 * Math.sqrt(t.miles / hi)).toFloat() * d; c.drawCircle(px(t), py(t), r + 1.5f * d, fill(0xFF1B2030.toInt())); c.drawCircle(px(t), py(t), r, fill(clear(Report.WALK, 0.85f))); put += RectF(px(t) - r, py(t) - r, px(t) + r, py(t) + r) }
        for (t in l.sortedByDescending { it.miles }) { val r = (4 + 12 * Math.sqrt(t.miles / hi)).toFloat() * d; val q = txt(GymColors.TEXT, 12f); val tail = if (t.miles > 0) " ${Fmt.mi(t.miles)}" else ""; val w = q.measureText(t.name + tail)
            val at = listOf(px(t) + r + 5 * d to py(t) + 4 * d, px(t) - r - 5 * d - w to py(t) + 4 * d, px(t) - w / 2 to py(t) + r + 14 * d, px(t) - w / 2 to py(t) - r - 6 * d)
                .firstOrNull { (x, y) -> val b = RectF(x, y - 11 * d, x + w, y + 3 * d); b.left > 2 * d && b.right < width - 2 * d && b.top > 0 && b.bottom < height && put.none { RectF.intersects(it, b) } } ?: continue
            put += RectF(at.first, at.second - 11 * d, at.first + w, at.second + 3 * d); c.drawText(t.name, at.first, at.second, q); c.drawText(tail, at.first + q.measureText(t.name), at.second, txt(sp = 12f)) }
    }
}
