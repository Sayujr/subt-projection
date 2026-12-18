package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.HorizontalScrollView
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private fun pt(color: Int, sp: Float = 0f, d: Float = 1f, align: Paint.Align = Paint.Align.LEFT, bold: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    this.color = color; textAlign = align; if (sp > 0) textSize = sp * d
    if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
}

/** The trend chip stays selected when the page redraws (for example when the heart rate arrives). */
object OverloadState {
    var metric = GymOverload.Metric.VOLUME
    var range = GymOverload.Range.S8
    var weekN = 8
    var monthN = 6
    var muscleBack = 0
}

object OverloadColors {
    const val HOLD = 0xFF8B7CF6.toInt()
    const val VOLUME = 0xFF4EA1FF.toInt()
    const val LINE = 0xFF4F5767.toInt()
    const val SET_GREY = 0xFF9AA3B2.toInt()
    const val WARM_BG = 0xFF3A404E.toInt()
    const val INK = 0xFF0B0E13.toInt()
    const val WEEK_DIM = 0xFF2F5A94.toInt()
    const val MONTH_DIM = 0xFF2A7A5A.toInt()
    const val WHISKER = 0xFFC9D0DC.toInt()
    const val TREND = 0xFFFFC857.toInt()

    fun of(d: GymOverload.Dot) = when (d) { GymOverload.Dot.GREEN -> GymColors.GOOD; GymOverload.Dot.AMBER -> GymColors.WARN; GymOverload.Dot.GREY -> SET_GREY }
    fun text(d: GymOverload.Dot) = when (d) { GymOverload.Dot.GREEN -> GymColors.GOOD; GymOverload.Dot.AMBER -> GymColors.WARN; GymOverload.Dot.GREY -> GymColors.DIM }
    fun of(l: GymOverload.Level) = when (l) { GymOverload.Level.GOOD -> GymColors.GOOD; GymOverload.Level.LOW -> GymColors.WARN; GymOverload.Level.RED -> GymColors.BAD }
}

/**
 * Volume and work sets over the sessions of the chosen range: two lines, each scaled to its own range, the newest shown session's dots at the
 * right end. Dragging sideways moves back (and forward) in time one session per step; dates read "Nov 7" and are thinned when they would touch.
 */
class SessionChartView(ctx: Context, private val stats: List<GymOverload.SessionStat>, var range: GymOverload.Range, var end: Int) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    var onChange: (() -> Unit)? = null
    private var downX = 0f
    private var dragging = false
    private val x0 get() = 14 * d
    private val x1 get() = width - 14 * d

    init { end = end.coerceIn(GymOverload.minEnd(stats), max(0, stats.lastIndex)) }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (126 * d).roundToInt())

    private fun shown(): List<GymOverload.SessionStat> { val w = GymOverload.window(stats, range, end); return if (w.isEmpty()) emptyList() else stats.slice(w) }

    fun pickRange(r: GymOverload.Range) { range = r; invalidate(); onChange?.invoke() }

    /** "Nov 7 – Dec 4 · 8 sessions". */
    fun caption(): String {
        val s = shown()
        if (s.isEmpty()) return ""
        return "${GymOverload.dateLabel(s.first().date)} – ${GymOverload.dateLabel(s.last().date)} · ${s.size} sessions"
    }

    // Hold and slide reads a session (see [scrub]); a sideways drag that moves before the hold pages as before ([onTouchEvent]).
    private val scrubber = Scrubber.listener(this, hold = true) { x, _ -> scrub(x) }
    init { setOnTouchListener { v, e -> scrubber.onTouch(v, e); onTouchEvent(e); true } }

    /** The session under your finger: its date, volume and work sets, on the two lines as drawn. */
    private fun scrub(x: Float): Scrubber.Info? {
        val part = shown(); val n = part.size
        if (n == 0 || width <= 0) return null
        val top = 34 * d; val bot = 92 * d
        val i = if (n == 1) 0 else Scrubber.nearest(x, n, x0, x1)
        fun yOf(v: List<Double>, q: Double): Float { val lo = v.min(); val hi = max(v.max(), lo + 1e-6); return bot - (0.06f + 0.88f * ((q - lo) / (hi - lo)).toFloat()) * (bot - top) }
        val work = part.map { it.work.toDouble() }; val vol = part.map { it.volume }
        val s = part[i]
        return Scrubber.Info(if (n == 1) x1 else x0 + (x1 - x0) * i / (n - 1),
            listOf(Scrubber.Dot(yOf(vol, vol[i]), OverloadColors.VOLUME), Scrubber.Dot(yOf(work, work[i]), GymColors.GOOD)),
            listOf(Scrubber.Line(GymOverload.dateLabel(s.date)), Scrubber.Line(String.format(Locale.US, "volume %,d lb", Math.rint(s.volume).toLong()), OverloadColors.VOLUME),
                Scrubber.Line("${s.work} work set${if (s.work == 1) "" else "s"}", GymColors.GOOD)))
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (range == GymOverload.Range.ALL || stats.size < 3) return super.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; dragging = false; return true }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - downX
                if (!dragging && Math.abs(dx) > slop && e.eventTime - e.downTime < Scrubber.HOLD_MS) { dragging = true; parent?.requestDisallowInterceptTouchEvent(true) }
                if (dragging) {
                    val n = shown().size
                    val step = max(8 * d, (x1 - x0) / max(1, n - 1))
                    val moved = (dx / step).toInt()
                    if (moved != 0) {
                        downX += moved * step
                        val ne = (end - moved).coerceIn(GymOverload.minEnd(stats), stats.lastIndex)
                        if (ne != end) { end = ne; invalidate(); onChange?.invoke() }
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { dragging = false; parent?.requestDisallowInterceptTouchEvent(false); if (e.actionMasked == MotionEvent.ACTION_UP) performClick(); return true }
        }
        return super.onTouchEvent(e)
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onDraw(c: Canvas) {
        val top = 34 * d; val bot = 92 * d
        c.drawCircle(x0 + 6 * d, 11 * d, 5 * d, pt(OverloadColors.VOLUME)); c.drawText("volume", x0 + 16 * d, 15 * d, pt(OverloadColors.VOLUME, 12.5f, d))
        c.drawCircle(x0 + 100 * d, 11 * d, 5 * d, pt(GymColors.GOOD)); c.drawText("work sets", x0 + 110 * d, 15 * d, pt(GymColors.GOOD, 12.5f, d))
        val part = shown()
        val n = part.size
        if (n == 0) return
        fun x(i: Int) = if (n == 1) x1 else x0 + (x1 - x0) * i / (n - 1)
        fun line(v: List<Double>, color: Int) {
            val lo = v.min(); val hi = max(v.max(), lo + 1e-6)
            fun y(q: Double) = bot - (0.06f + 0.88f * ((q - lo) / (hi - lo)).toFloat()) * (bot - top)
            val p = Path()
            for ((i, q) in v.withIndex()) if (i == 0) p.moveTo(x(i), y(q)) else p.lineTo(x(i), y(q))
            c.drawPath(p, pt(color).apply { style = Paint.Style.STROKE; strokeWidth = 2.4f * d; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND })
            if (n <= 24) for (i in 0 until n - 1) c.drawCircle(x(i), y(v[i]), 2.6f * d, pt(color))
            c.drawCircle(x(v.size - 1), y(v.last()), 6 * d, pt(color))
        }
        line(part.map { it.work.toDouble() }, GymColors.GOOD); line(part.map { it.volume }, OverloadColors.VOLUME)
        val t = pt(GymColors.FAINT, 11.5f, d, Paint.Align.CENTER)
        var edge = Float.MAX_VALUE // left edge of the label drawn last (newest first), so nothing overlaps
        for (i in n - 1 downTo 0) {
            val l = GymOverload.dateLabel(part[i].date); val hw = t.measureText(l) / 2
            val cx = x(i).coerceIn(hw, width - hw)
            if (cx + hw + 6 * d <= edge) { c.drawText(l, cx, 112 * d, t); edge = cx - hw }
        }
    }
}

/** One exercise: the top work-set weight over recent sessions, then today's dot on whiskers showing today's expected range. */
class ExLineView(ctx: Context, private val points: List<Double>, private val today: Double, private val lo: Double?, private val hi: Double?, private val color: Int, private val valueLabel: String? = null) : View(ctx) {
    private val d = resources.displayMetrics.density
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (74 * d).roundToInt())

    init { Scrubber.attach(this, hold = true) { x, _ -> scrub(x) } }

    private fun fmt(v: Double) = if (valueLabel != null) String.format(Locale.US, "%,d lb", Math.rint(v).toLong()) else "${Gym.n1(Math.rint(v))} lb"

    /** Hold and slide: each earlier session's value, then today's with its expected range. */
    private fun scrub(x: Float): Scrubber.Info? {
        if (width <= 0) return null
        val w = width.toFloat(); val x0 = 8 * d; val xw = w - 52 * d; val top = 14 * d; val bot = 62 * d
        val all = points + listOfNotNull(today, lo, hi)
        val vlo = all.min(); val vhi = max(all.max(), vlo + 1.0)
        fun y(v: Double) = bot - ((v - vlo) / (vhi - vlo)).toFloat() * (bot - top)
        val n = points.size
        fun px(i: Int) = if (n == 0) xw else x0 + (xw - x0 - 36 * d) * i / max(1, n - 1).toFloat()
        val k = (0..n).minByOrNull { i -> Math.abs((if (i == n) xw else px(i)) - x) } ?: n
        if (k == n) {
            val lines = mutableListOf(Scrubber.Line("Today"), Scrubber.Line(fmt(today), color))
            if (lo != null && hi != null) lines += Scrubber.Line(if (hi - lo > 0.5) "range ${Gym.n1(Math.rint(lo))}–${Gym.n1(Math.rint(hi))} lb" else "target ${Gym.n1(Math.rint(hi))} lb", OverloadColors.WHISKER)
            return Scrubber.Info(xw, listOf(Scrubber.Dot(y(today), color)), lines)
        }
        val ago = n - k
        val v = points[k]
        return Scrubber.Info(px(k), listOf(Scrubber.Dot(y(v), OverloadColors.LINE)),
            listOf(Scrubber.Line(if (ago == 1) "Last session" else "$ago sessions ago"), Scrubber.Line(fmt(v), GymColors.DIM)))
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val x0 = 8 * d; val xw = w - 52 * d; val top = 14 * d; val bot = 62 * d
        val all = points + listOfNotNull(today, lo, hi)
        val vlo = all.min(); val vhi = max(all.max(), vlo + 1.0)
        fun y(v: Double) = bot - ((v - vlo) / (vhi - vlo)).toFloat() * (bot - top)
        val n = points.size
        fun x(i: Int) = if (n == 0) xw else x0 + (xw - x0 - 36 * d) * i / max(1, n - 1).toFloat()
        if (lo != null && hi != null) {
            val wp = pt(OverloadColors.WHISKER).apply { strokeWidth = 2 * d; style = Paint.Style.STROKE }
            val yl = y(lo); val yh = y(hi)
            if (hi - lo > 0.5) c.drawLine(xw, yh, xw, yl, wp)
            c.drawLine(xw - 5 * d, yh, xw + 5 * d, yh, wp)
            if (hi - lo > 0.5) c.drawLine(xw - 5 * d, yl, xw + 5 * d, yl, wp)
            val lab = pt(GymColors.DIM, 12f, d)
            val hiY = yh + 4 * d; val loY = if (hi - lo > 0.5) max(yl + 4 * d, hiY + 14 * d) else hiY
            c.drawText(Gym.n1(Math.rint(hi)), xw + 12 * d, hiY, lab)
            if (hi - lo > 0.5) c.drawText(Gym.n1(Math.rint(lo)), xw + 12 * d, loY, lab)
        }
        val lp = Path()
        for ((i, v) in points.withIndex()) if (i == 0) lp.moveTo(x(i), y(v)) else lp.lineTo(x(i), y(v))
        if (points.isEmpty()) lp.moveTo(xw, y(today)) else lp.lineTo(xw, y(today))
        c.drawPath(lp, pt(OverloadColors.LINE).apply { style = Paint.Style.STROKE; strokeWidth = 2 * d; strokeJoin = Paint.Join.ROUND })
        for ((i, v) in points.withIndex()) c.drawCircle(x(i), y(v), 3.5f * d, pt(OverloadColors.LINE))
        c.drawCircle(xw, y(today), 7.5f * d, pt(color))
        if (valueLabel != null) {
            val lab = pt(GymColors.DIM, 12f, d)
            c.drawText(valueLabel, xw + 12 * d, y(today) + 4 * d, lab)
            c.drawText("lb", xw + 12 * d, y(today) + 18 * d, lab)
        }
    }
}

class SetTile(val text: String, val kind: Kind, val color: Int) { enum class Kind { WARM, WORK, HOLD } }

/** Set tiles that wrap: grey = warm-up, coloured = work set, purple diamond = iso hold. */
class TilesView(ctx: Context, private val tiles: List<SetTile>) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val tp = pt(OverloadColors.INK, 13.5f, d, Paint.Align.CENTER, bold = true)
    private val rects = ArrayList<RectF>()
    private val th get() = 28 * d
    private val gap get() = 6 * d

    override fun onMeasure(w: Int, h: Int) {
        val width = getDefaultSize(0, w)
        rects.clear()
        var x = 0f; var y = 0f
        for (t in tiles) {
            val tw = if (t.kind == SetTile.Kind.HOLD) 24 * d else max(36 * d, tp.measureText(t.text) + 22 * d)
            if (x > 0 && x + tw > width) { x = 0f; y += th + gap }
            rects += RectF(x, y, x + tw, y + th)
            x += tw + gap
        }
        setMeasuredDimension(width, (if (rects.isEmpty()) 0f else rects.last().bottom).roundToInt())
    }

    override fun onDraw(c: Canvas) {
        for ((i, t) in tiles.withIndex()) {
            val r = rects.getOrNull(i) ?: continue
            when (t.kind) {
                SetTile.Kind.HOLD -> {
                    val cx = r.centerX(); val cy = r.centerY(); val s = 9 * d
                    c.drawPath(Path().apply { moveTo(cx, cy - s); lineTo(cx + s, cy); lineTo(cx, cy + s); lineTo(cx - s, cy); close() }, pt(t.color))
                }
                SetTile.Kind.WARM -> {
                    c.drawRoundRect(r, 6 * d, 6 * d, pt(OverloadColors.WARM_BG))
                    c.drawText(t.text, r.centerX(), r.centerY() + 5 * d, pt(GymColors.DIM, 13.5f, d, Paint.Align.CENTER))
                }
                SetTile.Kind.WORK -> {
                    c.drawRoundRect(r, 6 * d, 6 * d, pt(t.color))
                    c.drawText(t.text, r.centerX(), r.centerY() + 5 * d, tp)
                }
            }
        }
    }
}

/**
 * Bars with labels under them (the newest is the bright one while it is the current week / month), an optional rolling-average line through the
 * bar tops and a dashed overall-average line. Dragging sideways pages back and forward one bar per step through [onPage] (+1 = older).
 */
class BarsView(ctx: Context, private var labels: List<String>, private var values: List<Double>, private val dim: Int, private val bright: Int,
               private var trend: List<Double?> = emptyList(), private var avg: Double? = null, private var highlightLast: Boolean = true) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    var onPage: ((Int) -> Unit)? = null
    /** The scrub label's value text (the measure shown) and the names of the bars (else their labels). */
    var valueText: (Double) -> String = { Math.rint(it).toLong().toString() }
    var names: List<String> = emptyList()
    private var downX = 0f
    private var dragging = false
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (100 * d).roundToInt())

    // Hold and slide reads a bar (see [scrub]); a sideways drag that moves before the hold pages as before ([onTouchEvent]).
    private val scrubber = Scrubber.listener(this, hold = true) { x, _ -> scrub(x) }
    init { setOnTouchListener { v, e -> scrubber.onTouch(v, e); onTouchEvent(e); true } }

    /** The bar under your finger: its value, the rolling average and the overall average there (dots on those two lines). */
    private fun scrub(x: Float): Scrubber.Info? {
        val n = values.size
        if (n == 0 || width <= 0) return null
        val slot = width.toFloat() / n
        val i = (x / slot).toInt().coerceIn(0, n - 1)
        val mx = max(max(values.max(), trend.filterNotNull().maxOrNull() ?: 0.0), max(avg ?: 0.0, 1e-6)); val top = 8 * d; val bot = 78 * d
        fun y(v: Double) = bot - (v / mx).toFloat() * (bot - top)
        val barCol = if (highlightLast && i == n - 1) bright else dim
        val dots = ArrayList<Scrubber.Dot>()
        val lines = mutableListOf(Scrubber.Line((names.getOrNull(i) ?: labels.getOrNull(i) ?: "") + if (highlightLast && i == n - 1) " (so far)" else ""),
            Scrubber.Line(valueText(values[i]), barCol))
        trend.getOrNull(i)?.let { t -> dots += Scrubber.Dot(y(t), OverloadColors.TREND); lines += Scrubber.Line("rolling avg ${valueText(t)}", OverloadColors.TREND) }
        avg?.let { a -> dots += Scrubber.Dot(y(a), 0xFFFFFFFF.toInt()); lines += Scrubber.Line("average ${valueText(a)}", Scrubber.WHITE) }
        return Scrubber.Info(slot * (i + 0.5f), dots, lines)
    }

    fun set(labels: List<String>, values: List<Double>, trend: List<Double?>, avg: Double?, highlightLast: Boolean) {
        this.labels = labels; this.values = values; this.trend = trend; this.avg = avg; this.highlightLast = highlightLast; invalidate()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val cb = onPage ?: return super.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; dragging = false; return true }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - downX
                if (!dragging && Math.abs(dx) > slop && e.eventTime - e.downTime < Scrubber.HOLD_MS) { dragging = true; parent?.requestDisallowInterceptTouchEvent(true) }
                if (dragging) {
                    val slot = max(12 * d, width.toFloat() / max(1, values.size))
                    val moved = (dx / slot).toInt()
                    if (moved != 0) { downX += moved * slot; cb(moved) }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { dragging = false; parent?.requestDisallowInterceptTouchEvent(false); if (e.actionMasked == MotionEvent.ACTION_UP) performClick(); return true }
        }
        return super.onTouchEvent(e)
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val n = values.size
        if (n == 0) return
        val slot = w / n; val bw = slot * 0.74f
        val mx = max(max(values.max(), trend.filterNotNull().maxOrNull() ?: 0.0), max(avg ?: 0.0, 1e-6)); val top = 8 * d; val bot = 78 * d
        val t = pt(GymColors.FAINT, 11.5f, d, Paint.Align.CENTER)
        fun y(v: Double) = bot - (v / mx).toFloat() * (bot - top)
        for (i in 0 until n) {
            val cx = slot * (i + 0.5f)
            val h = max(2 * d, (values[i] / mx).toFloat() * (bot - top))
            c.drawRoundRect(RectF(cx - bw / 2, bot - h, cx + bw / 2, bot), min(4 * d, bw / 2), min(4 * d, bw / 2), pt(if (highlightLast && i == n - 1) bright else dim))
        }
        avg?.let { a ->
            val yy = y(a)
            c.drawLine(0f, yy, w, yy, pt(0xFFFFFFFF.toInt()).apply { style = Paint.Style.STROKE; strokeWidth = 1.4f * d; alpha = 170; pathEffect = DashPathEffect(floatArrayOf(6 * d, 5 * d), 0f) })
        }
        if (trend.any { it != null }) {
            val p = Path(); var pen = false
            for (i in 0 until n) { val v = trend.getOrNull(i); if (v == null) { pen = false; continue }
                val cx = slot * (i + 0.5f); if (!pen) { p.moveTo(cx, y(v)); pen = true } else p.lineTo(cx, y(v)) }
            c.drawPath(p, pt(OverloadColors.TREND).apply { style = Paint.Style.STROKE; strokeWidth = 2.4f * d; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND })
        }
        var edge = Float.MAX_VALUE
        for (i in n - 1 downTo 0) {
            val hw = t.measureText(labels[i]) / 2; val cx = slot * (i + 0.5f)
            if (cx + hw + 4 * d <= edge) { c.drawText(labels[i], cx, 94 * d, t); edge = cx - hw }
        }
    }
}

/**
 * Sets per week for each muscle group against its aim (the white mark), every set counted: work sets solid, iso holds lighter, warm-ups faint,
 * the number is the total. Green from 75% of the aim, amber from 50%, red under half (by the total).
 */
class MuscleBarsView(ctx: Context, private val rows: List<GymOverload.MuscleRow>) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val rowH get() = 38 * d
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (rows.size * rowH).roundToInt())

    private fun tint(color: Int, alpha: Int) = (color and 0x00FFFFFF) or (alpha shl 24)

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val x0 = 108 * d; val x1 = w - 46 * d; val bh = 12 * d
        val nameP = pt(GymColors.TEXT, 14.5f, d); val valP = pt(GymColors.DIM, 13.5f, d, Paint.Align.RIGHT)
        val scale = 1.4 // the aim sits at 1/1.4 of the track
        for ((i, r) in rows.withIndex()) {
            val cy = rowH * i + rowH / 2
            c.drawText(r.group.label, 0f, cy + 5 * d, nameP)
            val track = RectF(x0, cy - bh / 2, x1, cy + bh / 2)
            c.drawRoundRect(track, bh / 2, bh / 2, pt(GymColors.TRACK))
            val col = OverloadColors.of(r.level)
            val aim = max(1, r.aim).toDouble()
            fun px(v: Double) = x0 + (x1 - x0) * (v / aim / scale).coerceIn(0.0, 1.0).toFloat()
            val wEnd = px(r.workPerWeek); val hEnd = px(r.workPerWeek + r.holdPerWeek); val mEnd = px(r.workPerWeek + r.holdPerWeek + r.warmPerWeek)
            c.save()
            c.clipPath(Path().apply { addRoundRect(track, bh / 2, bh / 2, Path.Direction.CW) })
            c.drawRect(hEnd, track.top, mEnd, track.bottom, pt(tint(col, 70)))
            c.drawRect(wEnd, track.top, hEnd, track.bottom, pt(tint(col, 140)))
            c.drawRect(x0, track.top, wEnd, track.bottom, pt(col))
            c.restore()
            val ax = x0 + (x1 - x0) / scale.toFloat()
            c.drawRect(ax - 1.2f * d, cy - 11 * d, ax + 1.2f * d, cy + 11 * d, pt(0xFFFFFFFF.toInt()))
            c.drawText("${r.shown}/${r.aim}", w, cy + 5 * d, valP)
        }
    }
}

/**
 * The logged gym day as progressive overload (backlog 5 Dec): the Today card, each exercise against its own trend, weekly / monthly trends
 * and the muscle-group card. Everything is computed by [GymOverload] from the Hevy cache; this class only builds views.
 */
class GymOverloadUi(private val ui: GymUi, private val a: Activity, private val b: GymPlan.Built) {
    private var metric: GymOverload.Metric
        get() = OverloadState.metric
        set(v) { OverloadState.metric = v }
    private val zone = ZoneId.systemDefault()

    private fun lb(v: Double) = String.format(Locale.US, "%,d lb", Math.rint(v).toLong())
    private fun short(title: String) = title.substringBefore(" (")

    fun render(col: LinearLayout, w: HevyWorkout, date: LocalDate) {
        val results = GymOverload.assessWorkout(w, b.hevy) { t -> Gym.liftOfExercise(t)?.let { GymStore.plannedWeight(a, date, it) } }
        todayCard(col, w, date, results)
        exercisesCard(col, results)
        trendsCard(col)
        muscleCard(col)
    }

    // ---------------------------------------------------------------- Today

    private fun todayCard(col: LinearLayout, w: HevyWorkout, date: LocalDate, results: List<GymOverload.ExResult>) {
        val c = ui.card(col)
        val stats = GymOverload.stats(b.hevy, zone)
        val idx = stats.indexOfLast { it.date == date }
        val st = stats.getOrNull(idx) ?: GymOverload.stat(w, zone)
        val prev = if (idx > 0) stats[idx - 1] else null
        val heading = (if (date == LocalDate.now()) "Today" else "Session") + " · " + date.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.US))
        ui.label(c, heading, "Overloaded = heavier, or more reps at the same weight, than the last time you did the exercise, with the top set at RPE ${Gym.n1(GymOverload.RPE_CAP)} or easier (or no RPE logged). A heavier top set at a harder RPE is amber and does not count. Volume is sets × reps × weight over work sets only: warm-ups and iso holds are left out. The chart shows volume and work sets per session, each line scaled to its own range: the chips pick the range (8 sessions, 4 weeks, 3 or 6 months, 1 year, all) and dragging the chart sideways moves back in time.")
        val (n, m) = GymOverload.overloadedCount(results)
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(6), 0, 0) }
        val left = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        ui.text(left, if (m == 0) "—" else "$n of $m", 30f, if (n == 0) GymColors.DIM else GymColors.GOOD, bold = true)
        ui.text(left, "exercises overloaded", 14f, GymColors.DIM, top = 2)
        row.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val right = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        ui.text(right, lb(st?.volume ?: 0.0), 30f, GymColors.TEXT, bold = true)
        val pct = if (prev != null && prev.volume > 0 && st != null) (st.volume - prev.volume) / prev.volume * 100 else null
        val vs = SpannableString("volume" + (pct?.let { " · ${if (it >= 0) "+" else "−"}${Math.abs(it).roundToInt()}% vs last" } ?: ""))
        if (pct != null) vs.setSpan(ForegroundColorSpan(if (pct >= 0) GymColors.GOOD else GymColors.DIM), 9, vs.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        ui.text(right, vs, 14f, GymColors.DIM, top = 2)
        row.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        c.addView(row)
        if (st != null) {
            val s = SpannableString("${st.work} work sets · ${st.warm} warm-up${if (st.warm == 1) "" else "s"} · ${st.holds} iso hold${if (st.holds == 1) "" else "s"} ◆")
            s.setSpan(ForegroundColorSpan(OverloadColors.HOLD), s.length - 1, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            ui.text(c, s, 14.5f, GymColors.DIM, top = 8)
        }
        if (stats.size >= 2) {
            val chart = SessionChartView(a, stats, OverloadState.range, if (idx >= 0) idx else stats.lastIndex)
            val cap = TextView(a).apply { setTextColor(GymColors.FAINT); textSize = 13f }
            chart.onChange = { cap.text = chart.caption() }
            val chips = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(10), 0, 0) }
            fun chipsFill() {
                chips.removeAllViews()
                for (r in GymOverload.Range.entries) chips.addView(ui.chip(r.label, r == OverloadState.range) { OverloadState.range = r; chart.pickRange(r); chipsFill() },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ui.dp(6) })
            }
            chipsFill()
            c.addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
            ui.addView(c, chart, top = 4)
            cap.text = chart.caption()
            c.addView(cap)
        }
    }

    // ---------------------------------------------------------------- Each exercise

    private fun exercisesCard(col: LinearLayout, results: List<GymOverload.ExResult>) {
        val c = ui.card(col)
        ui.label(c, "Each exercise · today vs your trend", "The line is the top work-set weight in recent sessions. Today's dot sits on whiskers showing today's expected range: last time's top weight up to the target from the progression rules (big leg machines by the RIR table, other exercises by double progression to 10 reps, compounds by the planned weight). Dot colour: green = at or above the range with RPE ${Gym.n1(GymOverload.RPE_CAP)} or easier (or no RPE logged); amber = heavier but RPE over that; grey = held or inside the range. Being over target is never bad by itself. Whisker = today's expected range, dot colour = weight vs range + RPE. Tiles: grey = warm-up, coloured = work set, ◆ = iso hold (no range, no bar). A compound shows its top set and training max under the tiles.")
        if (results.isEmpty()) { ui.text(c, "No exercises logged", 13f, GymColors.FAINT, top = 6); return }
        for ((i, r) in results.withIndex()) {
            val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, ui.dp(12), 0, ui.dp(8)) }
            c.addView(View(a).apply { setBackgroundColor(GymColors.TRACK) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { topMargin = ui.dp(if (i == 0) 8 else 4) })
            c.addView(box)
            exercise(box, r)
        }
    }

    private fun exercise(box: LinearLayout, r: GymOverload.ExResult) {
        val top = r.top
        val sub = buildString {
            append(r.setsLabel)
            if (top != null) { append(" · top ${Gym.n1(Math.rint(top.weightLb))} lb · RPE "); append(r.topRpe?.let { Gym.n1(Math.rint(it * 10) / 10) } ?: "—") }
        }
        val head = SpannableString(short(r.title) + " " + sub)
        head.setSpan(ForegroundColorSpan(GymColors.DIM), short(r.title).length, head.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        head.setSpan(RelativeSizeSpan(0.8f), short(r.title).length, head.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        ui.text(box, head, 18f, GymColors.TEXT)
        val color = OverloadColors.of(r.dot)
        if (top != null) ui.addView(box, ExLineView(a, r.trend, top.weightLb, r.rangeLo, r.rangeHi, color), top = 4)
        val tiles = r.cls.map { k ->
            val s = k.set
            val wt = Gym.n1(Math.rint(s.weightLb))
            when (k.role) {
                GymRules.Role.WARMUP -> SetTile(wt, SetTile.Kind.WARM, OverloadColors.WARM_BG)
                GymRules.Role.HOLD -> SetTile("◆", SetTile.Kind.HOLD, OverloadColors.HOLD)
                GymRules.Role.WORK -> {
                    val cap = if (r.compound) GymOverload.MAIN_RPE_CAP else GymOverload.RPE_CAP
                    val c = if (r.dot == GymOverload.Dot.GREY || !r.compared) OverloadColors.SET_GREY
                    else if (GymRules.logged(s)?.let { it > cap + 0.01 } == true) GymColors.WARN else GymColors.GOOD
                    SetTile((if (k.top) "▲" else "") + "$wt×${s.reps}", SetTile.Kind.WORK, c)
                }
            }
        }
        ui.addView(box, TilesView(a, tiles), top = 6)
        ui.text(box, r.text, 14.5f, OverloadColors.text(r.dot), top = 8)
        for (pr in r.prs) ui.text(box, pr, 12.5f, GymColors.GOOD, top = 3)
        if (r.volume > 0 && r.volTrend.isNotEmpty()) {
            ui.text(box, "Work-set volume per session", 12.5f, GymColors.DIM, top = 8)
            ui.addView(box, ExLineView(a, r.volTrend, r.volume, null, null, color, String.format(Locale.US, "%,d", Math.rint(r.volume).toLong())), top = 2)
        }
        if (r.compound) {
            val lift = Gym.liftOfExercise(r.title)!!
            for (k in r.cls.filter { it.top }) {
                val t = k.set
                val e1 = Gym.e1rm(t.weightLb, t.reps, GymRules.logged(t))
                ui.text(box, "Top set ${Gym.n1(Math.rint(t.weightLb))}×${t.reps}" + (GymRules.logged(t)?.let { " @ RPE ${Gym.n1(it)}" } ?: " (no RPE)") + (e1?.let { " · e1RM ${Gym.n1(Math.rint(it))} lb" } ?: ""), 13f, GymColors.DIM, top = 3)
            }
            ui.text(box, b.targets.notes[lift] ?: "Training max ${Gym.n1(b.targets.tm.getValue(lift).tm)} lb", 12.5f, GymColors.GOOD, top = 3)
        }
    }

    // ---------------------------------------------------------------- Trends

    private fun trendsCard(col: LinearLayout) {
        val c = ui.card(col)
        val stats = GymOverload.stats(b.hevy, zone)
        val today = LocalDate.now()
        val chips = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        ui.label(c, "Trends", "Weekly and monthly bars of the chosen measure (chips: volume in lb, work sets or iso holds). Swipe a chart sideways, or use ‹ ›, to go back in time; the small chips next to each title set how many weeks or months show. The yellow line is the rolling average over the bars (4 weeks on the weekly chart, 3 months on the monthly one, full weeks and months only, so it stops before the current one); the dashed line is the average of every full week or month since your first session. The latest bar is the current week or month so far.")
        c.addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(chips); setPadding(0, ui.dp(8), 0, 0) })
        val body = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        c.addView(body)
        val wkView = BarsView(a, emptyList(), emptyList(), OverloadColors.WEEK_DIM, OverloadColors.VOLUME)
        val moView = BarsView(a, emptyList(), emptyList(), OverloadColors.MONTH_DIM, GymColors.GOOD)
        var wkBack = 0; var moBack = 0

        fun pager(title: String, sizes: List<Pair<String, Int>>, curSize: () -> Int, setSize: (Int) -> Unit, page: (Int) -> Unit, view: BarsView, redraw: () -> Unit) {
            val head = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(10), 0, 0) }
            head.addView(TextView(a).apply { text = title; textSize = 15f; setTextColor(GymColors.DIM) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val sz = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
            fun szFill() {
                sz.removeAllViews()
                for ((l, n) in sizes) sz.addView(ui.chip(l, n == curSize()) { setSize(n); redraw(); szFill() },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(4) })
            }
            szFill()
            head.addView(sz)
            fun arrow(t: String, delta: Int) = TextView(a).apply { text = t; textSize = 22f; setTextColor(GymColors.TEXT); gravity = Gravity.CENTER; setPadding(ui.dp(12), 0, ui.dp(12), 0); setOnClickListener { page(delta); redraw() } }
            head.addView(arrow("‹", 1)); head.addView(arrow("›", -1))
            body.addView(head)
            view.onPage = { dlt -> page(dlt); redraw() }
            ui.addView(body, view, top = 4)
        }

        fun fill() {
            chips.removeAllViews()
            for (m in GymOverload.Metric.entries) chips.addView(ui.chip(m.label, m == metric) { metric = m; fill() },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ui.dp(6) })
            val m0 = metric
            val vt: (Double) -> String = { v ->
                when (m0) {
                    GymOverload.Metric.VOLUME -> String.format(Locale.US, "%,d lb", Math.rint(v).toLong())
                    GymOverload.Metric.WORK -> "${Gym.n1(Math.rint(v * 10) / 10)} work sets"
                    GymOverload.Metric.HOLDS -> "${Gym.n1(Math.rint(v * 10) / 10)} iso holds"
                }
            }
            wkView.valueText = vt; moView.valueText = vt
            val ws = GymOverload.weeklySeries(stats, today, metric, OverloadState.weekN, wkBack)
            wkView.names = ws.buckets.map { "Week of ${GymOverload.dateLabel(it.start)}" }
            wkView.set(ws.buckets.map { it.label }, ws.buckets.map { it.value }, ws.trend, ws.average, wkBack == 0)
            val ms = GymOverload.monthlySeries(stats, today, metric, OverloadState.monthN, moBack)
            moView.names = ms.buckets.map { "${it.start.month.getDisplayName(java.time.format.TextStyle.SHORT, Locale.US)} ${it.start.year}" }
            moView.set(ms.buckets.map { it.label }, ms.buckets.map { it.value }, ms.trend, ms.average, moBack == 0)
        }
        body.removeAllViews()
        val maxWk = GymOverload.weeksBack(stats, today); val maxMo = GymOverload.monthsBack(stats, today)
        pager("Weekly", listOf("8" to 8, "13" to 13, "26" to 26, "52" to 52), { OverloadState.weekN }, { OverloadState.weekN = it },
            { wkBack = (wkBack + it).coerceIn(0, maxWk) }, wkView, ::fill)
        pager("Monthly", listOf("6" to 6, "12" to 12, "24" to 24), { OverloadState.monthN }, { OverloadState.monthN = it },
            { moBack = (moBack + it).coerceIn(0, maxMo) }, moView, ::fill)
        fill()
    }

    // ---------------------------------------------------------------- Muscle groups

    private fun muscleCard(col: LinearLayout) {
        val c = ui.card(col)
        val today = LocalDate.now()
        val maxBack = GymOverload.periodsBack(b.hevy, today, zone)
        ui.label(c, "Muscle groups · sets / week vs aim", "Sets per week in the month shown for each muscle group, against an aim you can change in Settings → Gym. Every set counts: work sets (solid), iso holds (lighter) and warm-ups (faint) are stacked, and the number at the right is the total. Exercises are mapped by the primary muscle of the Hevy exercise (built-in table when Hevy has none). Green from 75% of the aim, amber from 50%, red under half. The white mark is the aim. Use ‹ › to look at earlier months.")
        val body = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(6), 0, 0) }
        val title = TextView(a).apply { textSize = 16f; setTextColor(GymColors.TEXT); gravity = Gravity.CENTER }
        fun arrow(t: String, delta: Int) = TextView(a).apply { text = t; textSize = 24f; setTextColor(GymColors.TEXT); gravity = Gravity.CENTER; setPadding(ui.dp(16), 0, ui.dp(16), 0)
            setOnClickListener { val nb = (OverloadState.muscleBack + delta).coerceIn(0, maxBack); if (nb != OverloadState.muscleBack) { OverloadState.muscleBack = nb; fill(body, title) } } }
        head.addView(arrow("‹", 1)); head.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)); head.addView(arrow("›", -1))
        c.addView(head)
        c.addView(body)
        OverloadState.muscleBack = OverloadState.muscleBack.coerceIn(0, maxBack)
        fill(body, title)
    }

    private fun fill(body: LinearLayout, title: TextView) {
        val p = GymOverload.period(LocalDate.now(), OverloadState.muscleBack)
        title.text = if (p.to.isBefore(LocalDate.now()) || OverloadState.muscleBack > 0) p.label else "${p.label} so far"
        body.removeAllViews()
        val t = GymOverload.tally(b.hevy, p.from, p.to, GymStore.muscles(a), zone)
        val rows = GymOverload.muscleRows(t, p, GymStore.muscleAims(a))
        ui.addView(body, MuscleBarsView(a, rows), top = 8)
        val lag = GymOverload.lagging(rows, t, p)
        if (t.sessions == 0) ui.text(body, "No gym sessions in ${p.label}", 15f, GymColors.FAINT, top = 8)
        else if (lag == null) ui.text(body, "Every group is at 75% of its aim or better", 15f, GymColors.GOOD, top = 8)
        else {
            ui.text(body, "Lagging: ${lag.row.group.label} ${lag.row.shown} of ${lag.row.aim} sets/week", 19f, OverloadColors.of(lag.row.level), top = 12)
            ui.text(body, "Add ${lag.addPerSession} ${lag.exercise} set${if (lag.addPerSession == 1) "" else "s"} to each gym session → ${lag.resultPerWeek}/week", 15f, GymColors.DIM, top = 3)
        }
    }
}
