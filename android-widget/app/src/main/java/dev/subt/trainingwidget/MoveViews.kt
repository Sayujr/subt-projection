package dev.subt.trainingwidget

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import java.time.LocalDate
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A chart you read with a finger: the pick under it stays after lifting. */
abstract class PickView(ctx: Context, private val dpHigh: Int) : View(ctx) {
    protected val d = resources.displayMetrics.density
    protected var picked: Int? = null
    var onPick: ((Int) -> Unit)? = null
    protected abstract fun at(x: Float): Int?
    override fun onMeasure(ws: Int, hs: Int) = setMeasuredDimension(MeasureSpec.getSize(ws), (dpHigh * d).toInt())
    protected val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11 * d; color = GymColors.DIM; textAlign = Paint.Align.CENTER }
    protected val bold = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11.5f * d; color = GymColors.TEXT; textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.BOLD) }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_MOVE) {
            if (e.actionMasked == MotionEvent.ACTION_MOVE) parent?.requestDisallowInterceptTouchEvent(true)
            val i = at(e.x)
            if (i != null && i != picked) { picked = i; performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); onPick?.invoke(i); invalidate() }
        }
        return true
    }
}

/** One bar for each waking hour: white with a walk, grey without, amber while it is still open. */
class MoveHoursView(ctx: Context, private val day: Moves.Day, now: Int?) : PickView(ctx, 74) {
    private val st = day.states(now)
    private val steps = st.indices.map { day.raw.steps.getOrElse(day.start + it) { 0 } }
    init { contentDescription = "Hours with a walk: ${st.count { it == Moves.H.WALKED }} of ${Moves.HOURS}" }
    override fun at(x: Float) = (x / (width / st.size.toFloat())).toInt().coerceIn(0, st.size - 1)
    override fun onDraw(c: Canvas) {
        val slot = width / st.size.toFloat(); val bot = height - 18 * d; val top = 4 * d; val p = Paint(Paint.ANTI_ALIAS_FLAG)
        for ((i, s) in st.withIndex()) {
            val walked = s == Moves.H.WALKED; val n = if (walked) max(steps[i], Moves.WALK) else steps[i]
            val f = when { walked -> 0.34 + 0.66 * min(1.0, sqrt(n / 2500.0)); s == Moves.H.AHEAD || s == Moves.H.FREE -> 0.16; else -> 0.12 + 0.12 * min(1.0, n / 100.0) }
            val r = RectF(slot * i + 1.5f * d, (bot - f * (bot - top)).toFloat(), slot * (i + 1) - 1.5f * d, bot)
            p.shader = if (walked) LinearGradient(0f, bot, 0f, top, Goals.G.MOVE.a, Goals.G.MOVE.b, Shader.TileMode.CLAMP) else null
            p.style = if (s == Moves.H.FREE) Paint.Style.STROKE else Paint.Style.FILL; p.strokeWidth = d
            p.color = when (s) { Moves.H.NOW -> 0xFFFFB43A.toInt(); Moves.H.AHEAD -> 0xFF3A4156.toInt(); Moves.H.FREE -> 0xFF7E8AA3.toInt(); else -> 0xFF566077.toInt() }
            c.drawRoundRect(r, 3 * d, 3 * d, p)
            if (picked == i) c.drawRoundRect(RectF(r).apply { inset(-d, -d) }, 4 * d, 4 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d; color = 0xFF4EA1FF.toInt() })
            if (i % 3 == 0) c.drawText("%02d".format(day.start + i), slot * (i + 0.5f), height - 4 * d, small)
        }
    }
    fun words(i: Int): String {
        val h = day.start + i; val t = "${Moves.hm(h * 60)}–${Moves.hm((h + 1) * 60)}"
        return "$t: " + when (st[i]) {
            Moves.H.WALKED -> if (steps[i] >= Moves.WALK) "${"%,d".format(java.util.Locale.US, steps[i])} steps" else "gym session, run or ride"
            Moves.H.NOW -> "${steps[i]} steps so far"; Moves.H.AHEAD -> "no steps seen yet"; Moves.H.FREE -> "in the air, not judged"; Moves.H.MISSED -> "${steps[i]} steps, no walk"
        }
    }
}

/** Each triangle grows while you sit and drops when you walk; red from an hour. */
class SitView(ctx: Context, private val day: Moves.Day, now: Int?) : PickView(ctx, 112) {
    val sits = day.sits(now)
    private val from = day.start * 60; private val to = min((day.start + Moves.HOURS) * 60, 1440)
    private val top = max(100, (sits.maxOfOrNull { it.min } ?: 0) + 12)
    init { contentDescription = "Minutes sat in a row: " + (sits.filter { it.min >= Moves.LONG }.ifEmpty { null }?.joinToString { "${Moves.span(it)}, ${Fmt.dur(it.min)}" } ?: "none over an hour") }
    private fun x(m: Int) = (m - from) * width / (to - from).toFloat()
    override fun at(x: Float): Int? = (from + x / width * (to - from)).toInt().let { m -> sits.indexOfFirst { m in it.from..it.to }.takeIf { it >= 0 } }
    override fun onDraw(c: Canvas) {
        val bot = height - 18 * d; val p = Paint(Paint.ANTI_ALIAS_FLAG)
        fun y(m: Int) = bot - (bot - 14 * d) * m / top
        p.color = 0x22FF5A52; c.drawRect(0f, 0f, width.toFloat(), y(Moves.LONG), p)
        for ((i, s) in sits.withIndex()) {
            val long = s.min >= Moves.LONG; p.color = if (long) 0xFFFF5A52.toInt() else 0xFFC8933A.toInt()
            val t = Path().apply { moveTo(x(s.from), bot); lineTo(x(s.to) - 0.5f * d, y(s.min)); lineTo(x(s.to) - 0.5f * d, bot); close() }
            c.drawPath(t, p)
            if (picked == i) c.drawPath(t, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d; color = Color.WHITE })
        }
        c.drawPath(Path().apply { moveTo(0f, y(Moves.LONG)); lineTo(width.toFloat(), y(Moves.LONG)) }, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * d; color = 0xFFFF7A7A.toInt(); pathEffect = DashPathEffect(floatArrayOf(5 * d, 4 * d), 0f) })
        // the longest first, so their labels win the room
        val used = ArrayList<RectF>()
        fun free(r: RectF) = used.none { RectF.intersects(it, r) }.also { if (it) used += r }
        for (s in sits.filter { it.min >= Moves.LONG }.sortedByDescending { it.min }) {
            val t = Fmt.dur(s.min); val w = bold.measureText(t) / 2; val cx = x(s.to).coerceIn(w, width - w)
            if (free(RectF(cx - w - 2 * d, y(s.min) - 15 * d, cx + w + 2 * d, y(s.min) - 1 * d))) c.drawText(t, cx, y(s.min) - 4 * d, bold)
        }
        val lab = Paint(small).apply { textAlign = Paint.Align.LEFT; color = 0xFFFF9A94.toInt() }; val t = "1 hour: Garmin's alert"; val w = lab.measureText(t)
        for (x0 in listOf(0f, width - w, (width - w) / 2)) if (free(RectF(x0, y(Moves.LONG) - 14 * d, x0 + w, y(Moves.LONG) - 1 * d))) { c.drawText(t, x0, y(Moves.LONG) - 4 * d, lab); break }
        for (h in day.start until day.start + Moves.HOURS step 3) c.drawText("%02d".format(h), x(h * 60) + 8 * d, height - 4 * d, small)
    }
    fun words(i: Int) = sits[i].let { "${Moves.span(it)}: ${SleepNights.long(it.min)} without a walk" }
}

/** Long sits of each of the last seven days. */
class LongSitsView(ctx: Context, private val days: List<Pair<LocalDate, Int?>>) : PickView(ctx, 84) {
    init { contentDescription = "Long sits: " + days.joinToString { (d, n) -> "${Goals.dm(d)} ${n ?: "not read"}" } }
    override fun at(x: Float) = (x / (width / days.size.toFloat())).toInt().coerceIn(0, days.size - 1)
    override fun onDraw(c: Canvas) {
        val slot = width / days.size.toFloat(); val bot = height - 18 * d; val top = 16 * d; val m = max(4, days.maxOf { it.second ?: 0 }); val p = Paint(Paint.ANTI_ALIAS_FLAG)
        for ((i, q) in days.withIndex()) {
            val n = q.second; val cx = slot * (i + 0.5f); val y = bot - (bot - top) * (n ?: 0) / m
            if (n == null) c.drawText("–", cx, bot - 3 * d, small)
            else {
                p.color = if (n == 0) 0xFF566077.toInt() else 0xFFFF5A52.toInt()
                val r = RectF(cx - slot * 0.32f, min(y, bot - 3 * d), cx + slot * 0.32f, bot); c.drawRoundRect(r, 3 * d, 3 * d, p); c.drawText("$n", cx, r.top - 4 * d, bold)
                if (picked == i) c.drawRoundRect(r, 3 * d, 3 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d; color = Color.WHITE })
            }
            c.drawText("${"MTWTFSS"[q.first.dayOfWeek.value - 1]}", cx, height - 4 * d, small)
        }
    }
}

/** The nights of a week, one bar each. */
class SleepWeekView(ctx: Context, private val art: SleepNights.Art) : PickView(ctx, 196) {
    init { contentDescription = "Sleep week: " + art.days.joinToString(". ") { SleepNights.words(it, art.nights[it]) } }
    override fun at(x: Float) = art.at(x, width.toFloat(), d)
    override fun onDraw(c: Canvas) = art.draw(c, width.toFloat(), height.toFloat(), d, picked)
}

/** Last night's four numbers as dots against the band of your usual range. */
class LastNightView(ctx: Context, private val n: LastNight.Night) : View(ctx) {
    private val d = resources.displayMetrics.density
    init { contentDescription = n.title + ". " + n.signs.joinToString(". ") { s -> "${s.kind.label} " + (s.value?.let { s.kind.text(it) } ?: "no reading") + if (s.lo != null) ", usual ${s.range}" else "" } }
    override fun onMeasure(ws: Int, hs: Int) = setMeasuredDimension(MeasureSpec.getSize(ws), (162 * d).toInt())
    override fun onDraw(c: Canvas) {
        val mid = 52 * d; val half = 20 * d; val slot = width / n.signs.size.toFloat(); val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = 0xFF1F4A35.toInt(); c.drawRoundRect(RectF(0f, mid - half, width.toFloat(), mid + half), 5 * d, 5 * d, p)
        val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 12 * d; color = 0xFFC4CBD7.toInt() }
        for ((i, s) in n.signs.withIndex()) {
            val x = slot * (i + 0.5f); p.color = 0xFF3A4152.toInt(); p.strokeWidth = d; c.drawLine(x, 10 * d, x, 94 * d, p)
            s.place?.let { k -> p.color = if (s.off) 0xFFFFB43A.toInt() else 0xFF34E5A0.toInt(); c.drawCircle(x, mid - (k.coerceIn(-1.9, 1.9) * half).toFloat(), 6.5f * d, p) }
            c.drawText(s.kind.label, x, 112 * d, t)
            c.drawText(s.value?.let { s.kind.text(it) } ?: "–", x, 130 * d, Paint(t).apply { color = if (s.off) 0xFFFFC53D.toInt() else Color.WHITE; textSize = 15 * d; typeface = Typeface.create("sans-serif-medium", Typeface.BOLD) })
            c.drawText(when { s.value == null -> "no reading"; s.lo == null -> "too few nights"; else -> s.range }, x, 147 * d, Paint(t).apply { textSize = 11 * d; color = GymColors.DIM })
        }
    }
}

/** A hexagon badge. */
class BadgeView(ctx: Context, private val a: Int, private val b: Int, private val t: String) : View(ctx) {
    private val d = resources.displayMetrics.density
    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f; val r = min(cx, cy) - d
        fun hex(r: Float) = Path().apply { for (k in 0..5) { val an = Math.toRadians(60.0 * k - 90); val x = cx + r * Math.cos(an).toFloat(); val y = cy + r * Math.sin(an).toFloat(); if (k == 0) moveTo(x, y) else lineTo(x, y) }; close() }
        c.drawPath(hex(r), Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = LinearGradient(cx - r, cy - r, cx + r, cy + r, a, b, Shader.TileMode.CLAMP) })
        c.drawPath(hex(r * 0.8f), Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d; color = 0xB3FFFFFF.toInt() })
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = r * 0.5f; color = Color.WHITE; typeface = Typeface.create("sans-serif-medium", Typeface.BOLD) }
        c.drawText(t, cx, cy + r * 0.18f, p)
    }
}
