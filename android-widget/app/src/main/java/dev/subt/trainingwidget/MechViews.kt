package dev.subt.trainingwidget

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** The Mechanics page's colours: black screen, purple = Protect, pink = Perform (the approved Stryd-style look). */
object MechColors {
    const val BLACK = 0xFF000000.toInt()
    const val TILE = 0xFF141418.toInt()
    const val INNER = 0xFF1C1C22.toInt()
    const val TRACK = 0xFF2C2C34.toInt()
    const val PU = 0xFF7C6CFF.toInt()
    const val PK = 0xFFFF4FA0.toInt()
    const val PU_D = 0xFF463C96.toInt()
    const val PK_D = 0xFF962D5F.toInt()
    const val GRID = 0xFF30303A.toInt()

    fun mix(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        fun ch(s: Int) = (((a shr s) and 0xFF) + ((((b shr s) and 0xFF) - ((a shr s) and 0xFF)) * k)).roundToInt() and 0xFF
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** Protect only = purple, Perform only = pink, both = in between. */
    fun of(a: MechMath.Attr): Int = when { a.protect && a.perform -> mix(PU, PK, 0.5f); a.protect -> PU; else -> PK }
}

/** Shield (Protect) and bolt (Perform) marks. */
object MechMarks {
    fun shield(c: Canvas, x: Float, y: Float, s: Float, p: Paint) {
        val path = Path().apply { moveTo(x, y); lineTo(x + 14 * s, y + 4 * s); lineTo(x + 14 * s, y + 12 * s); lineTo(x + 7 * s, y + 20 * s); lineTo(x, y + 12 * s); close() }
        p.style = Paint.Style.FILL; p.color = MechColors.PU; c.drawPath(path, p)
    }
    fun bolt(c: Canvas, x: Float, y: Float, s: Float, p: Paint) {
        val pts = listOf(8f to 0f, 0f to 11f, 6f to 11f, 3f to 21f, 13f to 8f, 7f to 8f, 10f to 0f)
        val path = Path(); pts.forEachIndexed { i, (a, b) -> if (i == 0) path.moveTo(x + a * s, y + b * s) else path.lineTo(x + a * s, y + b * s) }; path.close()
        p.style = Paint.Style.FILL; p.color = MechColors.PK; c.drawPath(path, p)
    }
}

/** Shield and / or bolt after an attribute's name. */
class MechTagView(ctx: Context, private val prot: Boolean, private val perf: Boolean) : View(ctx) {
    private val dp = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(((if (prot) 16 else 0) + (if (perf) 16 else 0) + 4).let { (it * dp).roundToInt() }, (20 * dp).roundToInt())
    override fun onDraw(c: Canvas) {
        val s = dp * 0.75f; var x = 2 * dp
        if (prot) { MechMarks.shield(c, x, 3 * dp, s, p); x += 16 * dp }
        if (perf) MechMarks.bolt(c, x, 3 * dp, s, p)
    }
}

/**
 * The Mechanics gauge: two half arcs. Protect (purple) is the outer arc and fills from the left; Perform (pink) is the inner arc and
 * fills from the right, so they meet and overlap near the top. The two scores sit under it with their marks.
 */
class MechGauge(ctx: Context, private val protect: Double?, private val perform: Double?) : View(ctx) {
    private val dp = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.TEXT; textSize = 13.5f * dp; typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) }

    override fun onDraw(c: Canvas) {
        if (width <= 0) return
        val wd = 7 * dp
        val ro = minOf(width / 2f - wd, height - 24 * dp - wd)
        val ri = ro - 12 * dp
        val cx = width / 2f; val cy = wd + ro
        p.style = Paint.Style.STROKE; p.strokeWidth = wd; p.strokeCap = Paint.Cap.BUTT
        val o = RectF(cx - ro, cy - ro, cx + ro, cy + ro); val i = RectF(cx - ri, cy - ri, cx + ri, cy + ri)
        p.color = MechColors.TRACK; c.drawArc(o, 180f, 180f, false, p); c.drawArc(i, 180f, 180f, false, p)
        protect?.let { p.color = MechColors.PU; c.drawArc(o, 180f, 180f * it.toFloat().coerceIn(0f, 1f), false, p) }
        perform?.let { val sw = 180f * it.toFloat().coerceIn(0f, 1f); p.color = MechColors.PK; c.drawArc(i, 360f - sw, sw, false, p) }
        val y = cy + 8 * dp
        MechMarks.shield(c, cx - ro + 2 * dp, y, 0.7f * dp, p)
        c.drawText(protect?.let { "${(it * 100).roundToInt()}" } ?: "–", cx - ro + 16 * dp, y + 13 * dp, t)
        MechMarks.bolt(c, cx + 6 * dp, y, 0.7f * dp, p)
        c.drawText(perform?.let { "${(it * 100).roundToInt()}" } ?: "–", cx + 19 * dp, y + 13 * dp, t)
    }
}

/** The 5-attribute radar with a purple-to-pink fill (null scores sit at the middle and are labelled "–"). */
class MechRadar(ctx: Context, private val attrs: List<MechMath.Attr>, private val vals: List<Double?>) : View(ctx) {
    private val dp = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val name = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.DIM; textSize = 13f * dp; textAlign = Paint.Align.CENTER }
    private val num = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.TEXT; textSize = 14f * dp; textAlign = Paint.Align.CENTER; typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) }

    override fun onDraw(c: Canvas) {
        if (width <= 0) return
        val n = attrs.size
        val cx = width / 2f; val cy = height / 2f + 6 * dp
        val r = minOf(width / 2f - 56 * dp, height / 2f - 40 * dp)
        fun pt(k: Int, f: Double): Pair<Float, Float> { val a = Math.toRadians(-90.0 + 360.0 / n * k); return (cx + r * f * cos(a)).toFloat() to (cy + r * f * sin(a)).toFloat() }
        p.style = Paint.Style.STROKE; p.strokeWidth = 1f; p.color = MechColors.GRID
        for (f in listOf(0.33, 0.66, 1.0)) {
            val path = Path(); for (k in 0 until n) { val (x, y) = pt(k, f); if (k == 0) path.moveTo(x, y) else path.lineTo(x, y) }; path.close(); c.drawPath(path, p)
        }
        for (k in 0 until n) { val (x, y) = pt(k, 1.0); c.drawLine(cx, cy, x, y, p) }
        val pts = (0 until n).map { pt(it, (vals[it] ?: 0.0).coerceIn(0.02, 1.0)) }
        val poly = Path(); pts.forEachIndexed { i, (x, y) -> if (i == 0) poly.moveTo(x, y) else poly.lineTo(x, y) }; poly.close()
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(cx - r * 0.6f, 0f, cx + r * 0.8f, 0f, MechColors.PU_D, MechColors.PK_D, Shader.TileMode.CLAMP); p.alpha = 190
        c.drawPath(poly, p); p.shader = null; p.alpha = 255
        p.style = Paint.Style.STROKE; p.strokeWidth = 2.5f * dp
        p.shader = LinearGradient(cx - r * 0.6f, 0f, cx + r * 0.8f, 0f, MechColors.PU, MechColors.PK, Shader.TileMode.CLAMP)
        c.drawPath(poly, p); p.shader = null
        p.style = Paint.Style.FILL
        for (k in 0 until n) { p.color = MechColors.of(attrs[k]); c.drawCircle(pts[k].first, pts[k].second, 4.5f * dp, p) }
        for (k in 0 until n) {
            val (x, y) = pt(k, 1.0)
            val dx = x - cx; val dy = y - cy
            val lx = x + dx / r * 34 * dp; val ly = y + dy / r * 22 * dp
            c.drawText(attrs[k].label, lx, ly, name)
            c.drawText(MechMath.pct(vals[k]), lx, ly + 17 * dp, num)
        }
    }
}

/** A Trends row's track: 10 segments 0–100%, the 8-week range, the previous score above and the latest as a dot with its number under. */
class MechRangeBar(ctx: Context, private val color: Int, private val tr: MechMath.Trend) : View(ctx) {
    private val dp = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.FAINT; textSize = 11f * dp }
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.TEXT; textSize = 16f * dp; textAlign = Paint.Align.CENTER }

    override fun onDraw(c: Canvas) {
        if (width <= 0) return
        val x0 = 4 * dp; val x1 = width - 4 * dp; val ty = 24 * dp; val th = 8 * dp
        fun x(v: Double) = (x0 + (x1 - x0) * v.coerceIn(0.0, 1.0)).toFloat()
        p.style = Paint.Style.FILL; p.color = MechColors.TRACK
        val seg = (x1 - x0) / 10
        for (s in 0 until 10) c.drawRoundRect(RectF(x0 + s * seg + 1.5f * dp, ty, x0 + (s + 1) * seg - 1.5f * dp, ty + th), 3 * dp, 3 * dp, p)
        val lo = tr.lo; val hi = tr.hi
        if (lo != null && hi != null) { p.color = MechColors.mix(color, 0xFF1E1E28.toInt(), 0.55f); c.drawRoundRect(RectF(x(lo) - 2 * dp, ty, x(hi) + 2 * dp, ty + th), 4 * dp, 4 * dp, p) }
        tr.previous?.let { pv -> small.textAlign = Paint.Align.CENTER; c.drawText(MechMath.pct(pv), x(pv).coerceIn(x0 + 12 * dp, x1 - 12 * dp), ty - 8 * dp, small) }
        tr.latest?.let { v ->
            p.color = color; c.drawCircle(x(v), ty + th / 2, 9 * dp, p)
            c.drawText(MechMath.pct(v), x(v).coerceIn(x0 + 18 * dp, x1 - 18 * dp), ty + th + 24 * dp, big)
        }
        small.textAlign = Paint.Align.LEFT; c.drawText("0%", x0, ty + th + 14 * dp, small)
        small.textAlign = Paint.Align.RIGHT; c.drawText("100%", x1, ty + th + 14 * dp, small)
    }
}

/**
 * A line of values over dates (one dot per run or week), with an optional shaded band and marked days (strength weeks). Hold and slide
 * to read it; the label stays after you lift your finger and tapping it opens that run.
 */
class MechLine(
    ctx: Context, private val pts: List<Pt>, private val color: Int, private val unit: String, private val decimals: Int = 1,
    private val band: Pair<Double, Double>? = null, private val marks: Set<LocalDate> = emptySet(), private val zeroLine: Boolean = false,
) : View(ctx) {
    /** One point: day, value, a label line and what tapping the stuck label opens (null: nothing). */
    class Pt(val day: LocalDate, val v: Double, val label: String, val open: (() -> Unit)? = null)

    private val dp = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10.5f * dp; color = GymColors.FAINT }
    private val gl get() = 38 * dp
    private val gr get() = width - 6 * dp
    private val gt get() = 8 * dp
    private val gb get() = height - 18 * dp
    private var lo = 0.0; private var hi = 1.0
    private val d0 = pts.minOfOrNull { it.day.toEpochDay() } ?: 0L
    private val d1 = (pts.maxOfOrNull { it.day.toEpochDay() } ?: 1L).let { if (it <= d0) d0 + 1 else it }

    init {
        val all = pts.map { it.v } + listOfNotNull(band?.first, band?.second) + (if (zeroLine) listOf(0.0) else emptyList())
        if (all.isNotEmpty()) { lo = all.min(); hi = all.max() }
        val pad = ((hi - lo) * 0.12).coerceAtLeast(if (decimals == 0) 1.0 else 0.05)
        lo -= pad; hi += pad
        Scrubber.attach(this, hold = true) { x, _ -> scrub(x) }
    }

    private fun x(d: LocalDate) = (gl + (gr - gl) * (d.toEpochDay() - d0) / (d1 - d0).toDouble()).toFloat()
    private fun y(v: Double) = (gb - (gb - gt) * (v - lo) / (hi - lo)).toFloat()
    private fun f(v: Double) = String.format(Locale.US, "%.${decimals}f", v)

    private fun scrub(xf: Float): Scrubber.Info? {
        if (width <= 0 || pts.isEmpty()) return null
        val q = pts.minByOrNull { kotlin.math.abs(x(it.day) - xf) } ?: return null
        return Scrubber.Info(x(q.day), listOf(Scrubber.Dot(y(q.v), color)), listOf(
            Scrubber.Line(q.day.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.US))),
            Scrubber.Line(q.label, GymColors.DIM),
            Scrubber.Line("${f(q.v)} $unit".trim(), color),
        ), q.open)
    }

    override fun onDraw(c: Canvas) {
        if (width <= 0) return
        p.style = Paint.Style.FILL
        if (marks.isNotEmpty()) { p.color = 0x55FF4FA0; for (m in marks) { val xx = x(m); c.drawRect(xx - 3 * dp, gb - 10 * dp, xx + 3 * dp + (gr - gl) * 6 / (d1 - d0).toFloat(), gb, p) } }
        band?.let { (a, b) -> p.color = 0x22FFFFFF; c.drawRect(gl, y(b), gr, y(a), p) }
        p.style = Paint.Style.STROKE; p.strokeWidth = 1f; p.color = 0x339AA3B2
        for (k in 0..3) { val v = lo + (hi - lo) * k / 3; c.drawLine(gl, y(v), gr, y(v), p); c.drawText(f(v), 2 * dp, y(v) + 3.5f * dp, t) }
        if (zeroLine && lo < 0 && hi > 0) { p.color = 0x889AA3B2.toInt(); p.pathEffect = DashPathEffect(floatArrayOf(4 * dp, 4 * dp), 0f); c.drawLine(gl, y(0.0), gr, y(0.0), p); p.pathEffect = null }
        if (pts.isEmpty()) return
        val path = Path(); pts.forEachIndexed { i, q -> if (i == 0) path.moveTo(x(q.day), y(q.v)) else path.lineTo(x(q.day), y(q.v)) }
        p.color = color; p.strokeWidth = 1.8f * dp; c.drawPath(path, p)
        p.style = Paint.Style.FILL
        for (q in pts) { p.color = 0xFF000000.toInt(); c.drawCircle(x(q.day), y(q.v), 3.8f * dp, p); p.color = color; c.drawCircle(x(q.day), y(q.v), 2.7f * dp, p) }
        val fmt = DateTimeFormatter.ofPattern("d MMM", Locale.US)
        val a = LocalDate.ofEpochDay(d0).format(fmt); val b = LocalDate.ofEpochDay(d1).format(fmt)
        c.drawText(a, gl, height - 4 * dp, t); c.drawText(b, width - t.measureText(b) - 2 * dp, height - 4 * dp, t)
    }
}

/**
 * Dots on two axes (cadence vs step length, stiffness × form power). Optional median cross for quadrants, a [trail] joining the dots in
 * order (the weekly trail) and [quads] labels in the corners (top left, top right, bottom left, bottom right). Hold to read; tap the label to open.
 */
class MechScatter(
    ctx: Context, private val pts: List<Dot>, private val xName: String, private val yName: String,
    private val cross: Pair<Double, Double>? = null, private val xDec: Int = 0, private val yDec: Int = 2,
    private val trail: Boolean = false, private val quads: List<String>? = null,
) : View(ctx) {
    class Dot(val x: Double, val y: Double, val color: Int, val label: String, val open: (() -> Unit)? = null, val big: Boolean = false)

    private val dp = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10.5f * dp; color = GymColors.FAINT }
    private val gl get() = 40 * dp
    private val gr get() = width - 8 * dp
    private val gt get() = 10 * dp
    private val gb get() = height - 20 * dp
    private var x0 = 0.0; private var x1 = 1.0; private var y0 = 0.0; private var y1 = 1.0

    init {
        if (pts.isNotEmpty()) {
            x0 = pts.minOf { it.x }; x1 = pts.maxOf { it.x }; y0 = pts.minOf { it.y }; y1 = pts.maxOf { it.y }
            val px = ((x1 - x0) * 0.1).coerceAtLeast(0.5); val py = ((y1 - y0) * 0.1).coerceAtLeast(0.01)
            x0 -= px; x1 += px; y0 -= py; y1 += py
        }
        Scrubber.attach(this, hold = true) { x, y -> scrub(x, y) }
    }

    private fun sx(v: Double) = (gl + (gr - gl) * (v - x0) / (x1 - x0)).toFloat()
    private fun sy(v: Double) = (gb - (gb - gt) * (v - y0) / (y1 - y0)).toFloat()

    private fun scrub(xf: Float, yf: Float): Scrubber.Info? {
        if (width <= 0 || pts.isEmpty()) return null
        val q = pts.minByOrNull { val dx = sx(it.x) - xf; val dy = sy(it.y) - yf; dx * dx + dy * dy } ?: return null
        return Scrubber.Info(sx(q.x), listOf(Scrubber.Dot(sy(q.y), q.color)), listOf(
            Scrubber.Line(q.label),
            Scrubber.Line("$xName ${String.format(Locale.US, "%.${xDec}f", q.x)} · $yName ${String.format(Locale.US, "%.${yDec}f", q.y)}", q.color),
        ), q.open)
    }

    override fun onDraw(c: Canvas) {
        if (width <= 0) return
        p.style = Paint.Style.STROKE; p.strokeWidth = 1f; p.color = 0x339AA3B2
        c.drawLine(gl, gb, gr, gb, p); c.drawLine(gl, gt, gl, gb, p)
        cross?.let { (mx, my) ->
            p.color = 0x889AA3B2.toInt(); p.pathEffect = DashPathEffect(floatArrayOf(4 * dp, 4 * dp), 0f)
            c.drawLine(sx(mx), gt, sx(mx), gb, p); c.drawLine(gl, sy(my), gr, sy(my), p); p.pathEffect = null
        }
        quads?.takeIf { it.size == 4 }?.let { q ->
            val qt = Paint(t).apply { color = 0xFF8A90A0.toInt() }
            c.drawText(q[0], gl + 6 * dp, gt + 22 * dp, qt)
            c.drawText(q[1], gr - qt.measureText(q[1]) - 4 * dp, gt + 22 * dp, qt)
            c.drawText(q[2], gl + 6 * dp, gb - 6 * dp, qt)
            c.drawText(q[3], gr - qt.measureText(q[3]) - 4 * dp, gb - 6 * dp, qt)
        }
        if (trail && pts.size >= 2) {
            p.style = Paint.Style.STROKE; p.strokeWidth = 2f * dp; p.color = 0xFF6E64C8.toInt()
            val path = Path(); pts.forEachIndexed { i, q -> if (i == 0) path.moveTo(sx(q.x), sy(q.y)) else path.lineTo(sx(q.x), sy(q.y)) }
            c.drawPath(path, p)
        }
        p.style = Paint.Style.FILL
        for (q in pts) {
            val r = if (q.big) 5.5f * dp else 3.6f * dp
            p.color = 0xFF000000.toInt(); c.drawCircle(sx(q.x), sy(q.y), r + 1.2f * dp, p); p.color = q.color; c.drawCircle(sx(q.x), sy(q.y), r, p)
        }
        c.drawText(String.format(Locale.US, "%.${xDec}f", x0), gl, height - 5 * dp, t)
        val xr = String.format(Locale.US, "%.${xDec}f", x1); c.drawText(xr, gr - t.measureText(xr), height - 5 * dp, t)
        val xn = "$xName →"; c.drawText(xn, (gl + gr) / 2 - t.measureText(xn) / 2, height - 5 * dp, t)
        c.drawText(String.format(Locale.US, "%.${yDec}f", y1), 2 * dp, gt + 8 * dp, t)
        c.drawText(String.format(Locale.US, "%.${yDec}f", y0), 2 * dp, gb, t)
        c.drawText("$yName ↑", gl + 4 * dp, gt + 8 * dp, t)
    }
}

/** A row of percentile bars (post-run card, race readiness): label, value, bar 0–1. */
class MechBar(ctx: Context, private val frac: Double, private val color: Int) : View(ctx) {
    private val dp = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) {
        if (width <= 0) return
        val h = 7 * dp; val y = (height - h) / 2
        p.color = MechColors.TRACK; c.drawRoundRect(RectF(0f, y, width.toFloat(), y + h), h / 2, h / 2, p)
        p.color = color; c.drawRoundRect(RectF(0f, y, (width * frac.coerceIn(0.03, 1.0)).toFloat(), y + h), h / 2, h / 2, p)
    }
}

/** Ground time minute by minute through one run (5-minute average), with the slip point marked. Hold to read; tap the label to open [open]. */
class MechMinutes(ctx: Context, perMin: List<Double?>, private val slip: Int?, private val open: (() -> Unit)? = null) : View(ctx) {
    private val dp = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10.5f * dp; color = GymColors.FAINT }
    private val vals: List<Double?> = perMin.indices.map { i -> perMin.subList((i - 2).coerceAtLeast(0), (i + 3).coerceAtMost(perMin.size)).filterNotNull().takeIf { it.size >= 2 }?.average() }
    private val gl get() = 38 * dp
    private val gr get() = width - 6 * dp
    private val gt get() = 18 * dp
    private val gb get() = height - 18 * dp
    private var lo = 0.0; private var hi = 1.0

    init {
        val v = vals.filterNotNull()
        if (v.isNotEmpty()) { lo = v.min() - 3; hi = v.max() + 3 }
        Scrubber.attach(this, hold = true) { x, _ -> scrub(x) }
    }

    private fun x(m: Int) = (gl + (gr - gl) * m / (vals.size - 1).coerceAtLeast(1).toFloat())
    private fun y(v: Double) = (gb - (gb - gt) * (v - lo) / (hi - lo)).toFloat()

    private fun scrub(xf: Float): Scrubber.Info? {
        if (width <= 0) return null
        val m = Scrubber.nearest(xf, vals.size, gl, gr)
        val v = vals.getOrNull(m) ?: return null
        return Scrubber.Info(x(m), listOf(Scrubber.Dot(y(v), GymColors.LINK)), listOf(Scrubber.Line("Minute $m"), Scrubber.Line("${v.roundToInt()} ms ground time", GymColors.LINK)), open)
    }

    override fun onDraw(c: Canvas) {
        if (width <= 0 || vals.size < 2) return
        p.style = Paint.Style.STROKE; p.strokeWidth = 1f; p.color = 0x339AA3B2
        for (k in 0..3) { val v = lo + (hi - lo) * k / 3; c.drawLine(gl, y(v), gr, y(v), p); c.drawText("${v.roundToInt()}", 2 * dp, y(v) + 3.5f * dp, t) }
        val path = Path(); var on = false
        vals.forEachIndexed { i, v -> if (v == null) on = false else if (!on) { path.moveTo(x(i), y(v)); on = true } else path.lineTo(x(i), y(v)) }
        p.color = GymColors.LINK; p.strokeWidth = 2f * dp; c.drawPath(path, p)
        slip?.let { s ->
            p.color = GymColors.WARN; p.strokeWidth = 1.6f * dp; c.drawLine(x(s), gt, x(s), gb, p)
            val l = "slips at $s min"; val tp = Paint(t).apply { color = GymColors.WARN; textSize = 11.5f * dp }
            c.drawText(l, (x(s) - tp.measureText(l) / 2).coerceIn(gl, gr - tp.measureText(l)), gt - 5 * dp, tp)
        }
        val every = when { vals.size <= 75 -> 15; vals.size <= 150 -> 30; else -> 60 }
        var m = 0
        while (m < vals.size) { val l = "$m"; c.drawText(l, (x(m) - t.measureText(l) / 2).coerceIn(gl - 4 * dp, width - t.measureText(l)), height - 4 * dp, t); m += every }
    }
}

/**
 * Ground time minute by minute for several long runs on one chart (5-minute averages of the power-adjusted line): the latest bold, the
 * others faint, the latest's slip point marked. Hold to read the run nearest your finger; the label stays and tapping it opens that run.
 */
class MechOverlay(ctx: Context, private val series: List<Series>) : View(ctx) {
    /** One run: per-minute values, its label ("Sun 13 Dec"), bold for the latest, its slip minute, and what tapping opens. */
    class Series(perMin: List<Double?>, val label: String, val bold: Boolean, val slip: Int?, val open: (() -> Unit)?) {
        val vals: List<Double?> = perMin.indices.map { i -> perMin.subList((i - 2).coerceAtLeast(0), (i + 3).coerceAtMost(perMin.size)).filterNotNull().takeIf { it.size >= 2 }?.average() }
    }

    private val dp = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10.5f * dp; color = GymColors.FAINT }
    private val gl get() = 38 * dp
    private val gr get() = width - 6 * dp
    private val gt get() = 18 * dp
    private val gb get() = height - 18 * dp
    private var lo = 0.0; private var hi = 1.0
    private val maxMin = (series.maxOfOrNull { it.vals.size } ?: 1).coerceAtLeast(2) - 1

    init {
        val v = series.flatMap { it.vals.filterNotNull() }
        if (v.isNotEmpty()) { lo = v.min() - 3; hi = v.max() + 3 }
        Scrubber.attach(this, hold = true) { x, y -> scrub(x, y) }
    }

    private fun x(m: Int) = gl + (gr - gl) * m / maxMin.toFloat()
    private fun y(v: Double) = (gb - (gb - gt) * (v - lo) / (hi - lo)).toFloat()

    private fun scrub(xf: Float, yf: Float): Scrubber.Info? {
        if (width <= 0 || series.isEmpty()) return null
        val m = Scrubber.nearest(xf, maxMin + 1, gl, gr)
        // the run whose line is nearest the finger at that minute (the latest when the finger is far from all)
        val s = series.filter { it.vals.getOrNull(m) != null }.minByOrNull { kotlin.math.abs(y(it.vals[m]!!) - yf) } ?: return null
        val v = s.vals[m]!!
        val col = if (s.bold) GymColors.LINK else 0xFFB4BCCB.toInt()
        return Scrubber.Info(x(m), listOf(Scrubber.Dot(y(v), col)),
            listOf(Scrubber.Line("${s.label} · ${MechNext.hm(m)}"), Scrubber.Line("${v.roundToInt()} ms ground time (power-adjusted)", col)), s.open)
    }

    override fun onDraw(c: Canvas) {
        if (width <= 0 || series.isEmpty()) return
        p.style = Paint.Style.STROKE; p.strokeWidth = 1f; p.color = 0x339AA3B2
        for (k in 0..3) { val v = lo + (hi - lo) * k / 3; c.drawLine(gl, y(v), gr, y(v), p); c.drawText("${v.roundToInt()}", 2 * dp, y(v) + 3.5f * dp, t) }
        for (s in series.sortedBy { it.bold }) {
            val path = Path(); var on = false
            s.vals.forEachIndexed { i, v -> if (v == null) on = false else if (!on) { path.moveTo(x(i), y(v)); on = true } else path.lineTo(x(i), y(v)) }
            p.color = if (s.bold) GymColors.LINK else 0x80707A90.toInt(); p.strokeWidth = (if (s.bold) 2.6f else 1.2f) * dp
            c.drawPath(path, p)
        }
        series.lastOrNull { it.bold }?.slip?.let { sl ->
            p.color = GymColors.WARN; p.strokeWidth = 1.6f * dp; c.drawLine(x(sl), gt, x(sl), gb, p)
            val l = "slips at $sl min"; val tp = Paint(t).apply { color = GymColors.WARN; textSize = 11.5f * dp }
            c.drawText(l, (x(sl) - tp.measureText(l) / 2).coerceIn(gl, gr - tp.measureText(l)), gt - 5 * dp, tp)
        }
        c.drawText("0", gl, height - 4 * dp, t)
        val end = "$maxMin min"; c.drawText(end, width - t.measureText(end) - 2 * dp, height - 4 * dp, t)
    }
}

/**
 * Stacked bars, one row each (runs per quadrant by month): each segment's width is its share of the row. Hold to read a segment; the label
 * stays and tapping it opens that segment's runs.
 */
class MechStack(ctx: Context, private val rows: List<Row>) : View(ctx) {
    class Seg(val value: Double, val color: Int, val text: String, val open: (() -> Unit)? = null)
    class Row(val label: String, val segs: List<Seg>)

    private val dp = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12.5f * dp; color = GymColors.DIM }
    private val gl get() = 46 * dp
    private val gr get() = width - 6 * dp
    private fun rowH() = height / rows.size.coerceAtLeast(1).toFloat()

    init { Scrubber.attach(this, hold = true) { x, y -> scrub(x, y) } }

    /** (left, right) of each segment of row [r], in view pixels. */
    private fun spans(r: Row): List<Pair<Float, Float>> {
        val tot = r.segs.sumOf { it.value }
        var x = gl
        return r.segs.map { sg -> val w = if (tot > 0) ((gr - gl) * sg.value / tot).toFloat() else 0f; val a = x; x += w; a to x }
    }

    private fun scrub(xf: Float, yf: Float): Scrubber.Info? {
        if (width <= 0 || rows.isEmpty()) return null
        val i = (yf / rowH()).toInt().coerceIn(0, rows.size - 1)
        val r = rows[i]; val sp = spans(r)
        val k = sp.indices.filter { sp[it].second > sp[it].first }.minByOrNull { j -> if (xf in sp[j].first..sp[j].second) 0f else minOf(kotlin.math.abs(xf - sp[j].first), kotlin.math.abs(xf - sp[j].second)) } ?: return null
        val sg = r.segs[k]
        return Scrubber.Info((sp[k].first + sp[k].second) / 2, listOf(Scrubber.Dot(rowH() * i + rowH() / 2, sg.color)), listOf(Scrubber.Line(r.label), Scrubber.Line(sg.text, sg.color)), sg.open)
    }

    override fun onDraw(c: Canvas) {
        if (width <= 0) return
        val h = rowH(); val bh = minOf(h * 0.62f, 22 * dp)
        rows.forEachIndexed { i, r ->
            val cy = h * i + h / 2
            c.drawText(r.label, 2 * dp, cy + 4.5f * dp, t)
            p.style = Paint.Style.FILL; p.color = MechColors.TRACK
            c.drawRect(gl, cy - bh / 2, gr, cy + bh / 2, p)
            spans(r).forEachIndexed { k, (a, b) -> if (b > a) { p.color = r.segs[k].color; c.drawRect(a, cy - bh / 2, b, cy + bh / 2, p) } }
        }
    }
}
