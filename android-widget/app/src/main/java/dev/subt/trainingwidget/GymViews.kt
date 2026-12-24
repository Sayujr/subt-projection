package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object GymColors {
    const val TEXT = 0xFFF2F4F8.toInt()
    const val DIM = 0xFF9AA3B2.toInt()
    const val FAINT = 0xFF6B7386.toInt()
    const val GOOD = 0xFF3DD68C.toInt()
    const val WARN = 0xFFFFC53D.toInt()
    const val BAD = 0xFFFF7A7A.toInt()
    const val LINK = 0xFF4EA1FF.toInt()
    const val TRACK = 0xFF2A3040.toInt()
    const val ORANGE = 0xFFF7933F.toInt()
    const val HEART = 0xFFFF7A8A.toInt()
    const val GREY = 0xFF9AA3B2.toInt()

    fun of(v: Gym.Verdict) = when (v) { Gym.Verdict.GREEN -> GOOD; Gym.Verdict.AMBER -> WARN; Gym.Verdict.RED -> BAD; Gym.Verdict.NONE -> DIM }

    fun lift(l: Gym.Lift?) = when (l) {
        Gym.Lift.SQUAT -> 0xFF3A6EA5.toInt(); Gym.Lift.DEADLIFT -> 0xFF8E5BD9.toInt(); Gym.Lift.PRESS -> 0xFFD9822B.toInt(); Gym.Lift.BENCH -> 0xFFC2506B.toInt(); null -> 0xFF4A5060.toInt()
    }
}

/** Small view-building helpers shared by the Gym screens: the same cards, labels, chips and ⓘ notes as the run pages. */
class GymUi(val a: Activity) {
    val d = a.resources.displayMetrics.density
    fun dp(v: Int) = (v * d).roundToInt()
    fun dpf(v: Float) = v * d

    fun text(parent: LinearLayout, t: CharSequence, sp: Float = 14f, color: Int = GymColors.TEXT, bold: Boolean = false, top: Int = 0): TextView {
        val tv = TextView(a).apply {
            text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color)
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setLineSpacing(dp(2).toFloat(), 1f); setPadding(0, dp(top), 0, 0)
        }
        parent.addView(tv)
        return tv
    }

    fun card(parent: LinearLayout): LinearLayout {
        val c = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundResource(R.drawable.tile_bg); setPadding(dp(14), dp(12), dp(14), dp(14)) }
        parent.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        return c
    }

    /** "LABEL ............ ⓘ" row; the ⓘ folds a note open under the card's heading. */
    fun label(parent: LinearLayout, t: String, note: String? = null, right: CharSequence? = null, rightColor: Int = GymColors.DIM) {
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        r.addView(TextView(a).apply { text = t.uppercase(); letterSpacing = 0.08f; setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (right != null) r.addView(TextView(a).apply { text = right; setTextColor(rightColor); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setPadding(0, 0, dp(6), 0) })
        val body = TextView(a).apply { text = note ?: ""; setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); setPadding(0, dp(6), 0, 0); visibility = View.GONE }
        if (note != null) r.addView(TextView(a).apply {
            text = "ⓘ"; setTextColor(GymColors.FAINT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); setPadding(dp(8), 0, 0, 0)
            contentDescription = "Explain"
            setOnClickListener { body.visibility = if (body.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        })
        parent.addView(r)
        if (note != null) parent.addView(body)
    }

    fun chip(t: String, selected: Boolean, onClick: () -> Unit) = TextView(a).apply {
        text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(if (selected) GymColors.TEXT else GymColors.DIM); maxLines = 1
        setBackgroundResource(if (selected) R.drawable.chip_on else R.drawable.chip_off)
        setPadding(dp(12), dp(8), dp(12), dp(8)); gravity = Gravity.CENTER
        setOnClickListener { onClick() }
    }

    fun chipRow(parent: LinearLayout, chips: List<TextView>) {
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
        chips.forEach { r.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) }) }
        parent.addView(r)
    }

    fun button(parent: LinearLayout, t: String, primary: Boolean = false, enabled: Boolean = true, onClick: () -> Unit): TextView {
        val b = TextView(a).apply {
            text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); gravity = Gravity.CENTER
            setTextColor(if (!enabled) GymColors.FAINT else if (primary) 0xFF0B0E13.toInt() else GymColors.TEXT)
            if (primary && enabled) {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                background = android.graphics.drawable.GradientDrawable().apply { setColor(GymColors.GOOD); cornerRadius = dp(12).toFloat() }
            } else setBackgroundResource(R.drawable.input_bg)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            if (enabled) setOnClickListener { onClick() }
        }
        parent.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        return b
    }

    /** Small buttons side by side (the Today gym card), wrapping their text instead of filling the width. */
    fun smallButtons(parent: LinearLayout, items: List<Triple<String, Boolean, () -> Unit>>) {
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
        for ((t, primary, onClick) in items) r.addView(TextView(a).apply {
            text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); gravity = Gravity.CENTER; maxLines = 1
            setTextColor(if (primary) 0xFF0B0E13.toInt() else GymColors.TEXT)
            if (primary) {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                background = android.graphics.drawable.GradientDrawable().apply { setColor(GymColors.GOOD); cornerRadius = dp(10).toFloat() }
            } else setBackgroundResource(R.drawable.input_bg)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener { onClick() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
        parent.addView(r)
    }

    fun header(parent: LinearLayout, title: String, sub: String, onBack: (() -> Unit)? = null, debug: (() -> Pair<String, List<String>>)? = null) {
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, dp(10)) }
        r.addView(TextView(a).apply { text = "‹"; textSize = 28f; setTextColor(GymColors.TEXT); setPadding(dp(4), 0, dp(14), 0); setOnClickListener { if (onBack != null) onBack() else a.finish() } })
        val t = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        t.addView(TextView(a).apply { text = title; textSize = 19f; setTextColor(GymColors.TEXT); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); maxLines = 2 })
        if (sub.isNotEmpty()) t.addView(TextView(a).apply { text = sub; textSize = 13f; setTextColor(GymColors.DIM) })
        r.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (debug != null) r.addView(TextView(a).apply {
            text = "⋮"; textSize = 22f; setTextColor(GymColors.DIM); setPadding(dp(8), 0, dp(4), 0); contentDescription = "More"
            setOnClickListener { v ->
                val m = android.widget.PopupMenu(a, v)
                m.menu.add("Copy debug info")
                m.setOnMenuItemClickListener { val (what, lines) = debug(); DebugLogActivity.copy(a, DebugLog.debugInfo(a, what, lines)); true }
                m.show()
            }
        })
        parent.addView(r)
    }

    fun row(parent: LinearLayout, left: CharSequence, right: CharSequence, rightColor: Int = GymColors.TEXT, sub: CharSequence? = null) {
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(9), 0, dp(3)) }
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        r.addView(TextView(a).apply { text = left; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(a).apply { text = right; setTextColor(rightColor); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); gravity = Gravity.END })
        box.addView(r)
        if (sub != null) box.addView(TextView(a).apply { text = sub; setTextColor(GymColors.FAINT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f) })
        parent.addView(box)
    }

    fun toast(t: String) = Toast.makeText(a, t, Toast.LENGTH_LONG).show()

    fun addView(parent: LinearLayout, v: View, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, top: Int = 0) =
        parent.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h).apply { topMargin = dp(top) })
}

// ======================================================================== chart views

private fun paint(color: Int, sp: Float = 0f, d: Float = 1f, align: Paint.Align = Paint.Align.LEFT) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    this.color = color; textAlign = align; if (sp > 0) textSize = sp * d
}

/** Range bar as in the mockup: track, target band, avg marker (white) and max marker (a green ▲, or amber / red per the verdict). */
class RangeBarView(ctx: Context, private val lo: Double, private val hi: Double, private val bandLo: Double, private val bandHi: Double,
                   private val avg: Double?, private val mx: Double?, private val color: Int, private val fmt: (Double) -> String) : View(ctx) {
    private val d = resources.displayMetrics.density
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (50 * d).roundToInt())

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        fun x(v: Double) = ((v - lo) / (hi - lo)).coerceIn(0.0, 1.0).toFloat() * w
        val ty = 24 * d; val th = 8 * d
        c.drawRoundRect(RectF(0f, ty, w, ty + th), th / 2, th / 2, paint(GymColors.TRACK))
        c.drawRoundRect(RectF(x(bandLo), ty, x(bandHi), ty + th), th / 2, th / 2, paint((GymColors.GOOD and 0x00FFFFFF) or 0x8C000000.toInt()))
        val lab = paint(GymColors.FAINT, 10f, d)
        lab.textAlign = Paint.Align.LEFT; c.drawText(fmt(lo), 0f, 48 * d, lab)
        lab.textAlign = Paint.Align.RIGHT; c.drawText(fmt(hi), w, 48 * d, lab)
        lab.textAlign = Paint.Align.CENTER
        if (x(bandLo) > 34 * d) c.drawText(fmt(bandLo), x(bandLo), 48 * d, lab)
        if (x(bandHi) < w - 34 * d) c.drawText(fmt(bandHi), x(bandHi), 48 * d, lab)
        val avgLeft = avg != null && mx != null && avg <= mx
        if (avg != null) {
            c.drawRoundRect(RectF(x(avg) - 1.5f * d, ty - 6 * d, x(avg) + 1.5f * d, ty + th + 6 * d), d, d, paint(0xFFFFFFFF.toInt()))
            val p = paint(0xFFFFFFFF.toInt(), 10.5f, d, if (avgLeft) Paint.Align.RIGHT else Paint.Align.LEFT)
            c.drawText("avg " + fmt(avg), x(avg) + (if (avgLeft) -4 else 4) * d, 14 * d, p)
        }
        if (mx != null) {
            val mxp = x(mx)
            c.drawRoundRect(RectF(mxp - 1.5f * d, ty - 6 * d, mxp + 1.5f * d, ty + th + 6 * d), d, d, paint(color))
            val tri = Path().apply { moveTo(mxp - 5 * d, ty - 7 * d); lineTo(mxp, ty - 14 * d); lineTo(mxp + 5 * d, ty - 7 * d); close() }
            c.drawPath(tri, paint(color))
            val p = paint(color, 10.5f, d, if (avgLeft) Paint.Align.LEFT else Paint.Align.RIGHT)
            c.drawText("max " + fmt(mx), mxp + (if (avgLeft) 8 else -8) * d, 14 * d, p)
        }
    }
}

class DotSet(val label: String, val rpe: Double, val warmup: Boolean, val color: Int, val assumed: Boolean = false)

/** RPE per set as dots (warm-ups grey) over the target band; each dot has its RPE above and "weight×reps" below. */
class SetDotsView(ctx: Context, private val sets: List<DotSet>, private val bandLo: Double, private val bandHi: Double) : View(ctx) {
    private val d = resources.displayMetrics.density
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (104 * d).roundToInt())

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val top = 22 * d; val bot = 80 * d
        fun y(r: Double) = bot - ((r - 5.0) / 5.5).coerceIn(0.0, 1.0).toFloat() * (bot - top)
        c.drawRoundRect(RectF(36 * d, y(bandHi), w, y(bandLo)), 4 * d, 4 * d, paint((GymColors.GOOD and 0x00FFFFFF) or 0x1F000000))
        c.drawText("RPE", 0f, 12 * d, paint(GymColors.FAINT, 10f, d))
        c.drawText("target ${Gym.n1(bandLo)}–${Gym.n1(bandHi)}", 58 * d, 12 * d, paint(GymColors.GOOD, 9.5f, d))
        if (sets.isEmpty()) return
        val slot = (w - 40 * d) / sets.size
        for ((i, s) in sets.withIndex()) {
            val cx = 40 * d + slot * (i + 0.5f)
            val cy = y(s.rpe)
            c.drawCircle(cx, cy, (if (s.warmup) 6 else 7) * d, paint(s.color))
            if (!s.warmup) c.drawText(Gym.n1(s.rpe) + (if (s.assumed) "*" else ""), cx, cy - 11 * d, paint(s.color, 10f, d, Paint.Align.CENTER))
            c.drawText(s.label, cx, 98 * d, paint(0xFFC9D0DC.toInt(), 10.5f, d, Paint.Align.CENTER))
        }
    }
}

class HrBlock(val from: Float, val to: Float, val label: String, val color: Int)

/** Heart rate over the session with the exercise blocks shaded. */
class HrView(ctx: Context, private val hr: List<Int>, private val blocks: List<HrBlock>) : View(ctx) {
    private val d = resources.displayMetrics.density
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (116 * d).roundToInt())

    init { Scrubber.attach(this, hold = true) { x, _ -> scrub(x) } }

    /** Hold and slide: time into the session, the block it falls in and the heart rate there (the same points the line uses). */
    private fun scrub(x: Float): Scrubber.Info? {
        val w = width.toFloat(); val x0 = 30 * d; val top = 10 * d; val bot = 92 * d
        if (hr.size < 2 || w <= x0) return null
        val step = max(1, hr.size / 240)
        val pts = hr.withIndex().filter { (i, v) -> i % step == 0 && v > 0 }
        if (pts.size < 2) return null
        val lo = pts.minOf { it.value }; val hi = max(pts.maxOf { it.value }, lo + 5)
        val j = Scrubber.nearest(x, pts.size, x0, w)
        val (idx, v) = pts[j]
        val xx = x0 + (w - x0) * j / (pts.size - 1)
        val frac = (xx - x0) / (w - x0)
        val blk = blocks.firstOrNull { frac >= it.from && frac <= it.to }
        val lines = mutableListOf(Scrubber.Line(SubtModel.time(idx * GymHr.STEP.toDouble()) + (blk?.let { " · ${it.label}" } ?: "")))
        lines += Scrubber.Line("♥ $v bpm", GymColors.HEART)
        return Scrubber.Info(xx, listOf(Scrubber.Dot(bot - (v - lo).toFloat() / (hi - lo) * (bot - top), GymColors.HEART)), lines)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val x0 = 30 * d; val top = 10 * d; val bot = 92 * d
        for (b in blocks) {
            c.drawRect(x0 + (w - x0) * b.from, top, x0 + (w - x0) * b.to, bot, paint((b.color and 0x00FFFFFF) or 0x30000000))
            c.drawText(b.label, x0 + (w - x0) * (b.from + b.to) / 2, 108 * d, paint(b.color, 10f, d, Paint.Align.CENTER))
        }
        if (hr.size < 2) return
        val step = max(1, hr.size / 240)
        val pts = hr.filterIndexed { i, v -> i % step == 0 && v > 0 }
        if (pts.size < 2) return
        val lo = pts.min(); val hi = max(pts.max(), lo + 5)
        val path = Path()
        for ((i, v) in pts.withIndex()) {
            val x = x0 + (w - x0) * i / (pts.size - 1); val y = bot - (v - lo).toFloat() / (hi - lo) * (bot - top)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        c.drawPath(path, paint(GymColors.HEART).apply { style = Paint.Style.STROKE; strokeWidth = 2 * d; strokeJoin = Paint.Join.ROUND })
        val t = paint(GymColors.FAINT, 10f, d)
        c.drawText("$hi", 0f, top + 8 * d, t); c.drawText("$lo", 0f, bot, t)
    }
}

class PathSeries(val label: String, val color: Int, val values: List<Double>)

/** Working weight per month: "every session clears" against "one repeat a month". */
class PathChartView(ctx: Context, private val months: List<String>, private val series: List<PathSeries>) : View(ctx) {
    private val d = resources.displayMetrics.density
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (120 * d).roundToInt())

    init { Scrubber.attach(this, hold = true) { x, _ -> scrub(x) } }

    /** Hold and slide: the month under your finger and each path's working weight. */
    private fun scrub(x: Float): Scrubber.Info? {
        val w = width.toFloat(); val x0 = 34 * d; val top = 10 * d; val bot = 98 * d
        val all = series.flatMap { it.values }
        val n = months.size
        if (all.isEmpty() || n == 0 || w <= x0) return null
        val lo = Math.floor(all.min() / 5) * 5; val hi = max(Math.ceil(all.max() / 5) * 5, lo + 10)
        fun y(v: Double) = bot - ((v - lo) / (hi - lo)).toFloat() * (bot - top)
        val i = Scrubber.nearest(x, n, x0, w)
        val dots = ArrayList<Scrubber.Dot>(); val lines = mutableListOf(Scrubber.Line(months[i]))
        for (sr in series) sr.values.getOrNull(i)?.let { v -> dots += Scrubber.Dot(y(v), sr.color); lines += Scrubber.Line("${sr.label} ${Gym.n1(v)} lb", sr.color) }
        return Scrubber.Info(x0 + (w - x0) * i / max(1, n - 1), dots, lines)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val x0 = 34 * d; val top = 10 * d; val bot = 98 * d
        val all = series.flatMap { it.values }
        if (all.isEmpty()) return
        val lo = Math.floor(all.min() / 5) * 5; val hi = max(Math.ceil(all.max() / 5) * 5, lo + 10)
        fun y(v: Double) = bot - ((v - lo) / (hi - lo)).toFloat() * (bot - top)
        val g = paint(GymColors.TRACK).apply { strokeWidth = d }
        for (k in 0..2) { val yy = top + (bot - top) * k / 2; c.drawLine(x0, yy, w, yy, g) }
        val t = paint(GymColors.FAINT, 10f, d)
        c.drawText(Gym.n1(hi), 0f, top + 8 * d, t); c.drawText(Gym.n1(lo), 0f, bot, t)
        val n = months.size
        for (s in series) {
            val path = Path()
            for ((i, v) in s.values.withIndex()) { val x = x0 + (w - x0) * i / max(1, n - 1); if (i == 0) path.moveTo(x, y(v)) else path.lineTo(x, y(v)) }
            c.drawPath(path, paint(s.color).apply { style = Paint.Style.STROKE; strokeWidth = 2.2f * d; strokeJoin = Paint.Join.ROUND })
        }
        for ((i, m) in months.withIndex()) if (n <= 8 || i % 2 == 0) c.drawText(m, x0 + (w - x0) * i / max(1, n - 1), 114 * d, paint(GymColors.FAINT, 10f, d, Paint.Align.CENTER))
    }
}

// ======================================================================== Today card and suggestions

object GymCards {
    private fun dayWord(d: LocalDate, today: LocalDate) = when (d) { today -> "Today"; today.plusDays(1) -> "Tomorrow"; else -> Gym.dayLabel(d) }

    /** Fatigue / missed prompts for the plan (the "How do you feel?" card is built separately). */
    fun suggestions(ctx: Context, b: GymPlan.Built): List<Gym.Suggestion> {
        val snap = Prefs.snapshot(ctx)
        val last = snap?.days?.lastOrNull()
        val hrvs = snap?.days?.takeLast(29)?.dropLast(1)?.mapNotNull { it.hrv }.orEmpty()
        val reason = Gym.fatigueReason(last?.form, last?.hrv, if (hrvs.size >= 7) hrvs.average() else null)
        val dismissed = ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE)
        val out = ArrayList<Gym.Suggestion>()
        Gym.fatigueSuggestion(b.days, b.sessions, b.today, reason)?.let { out += it }
        Gym.missedSuggestion(b.days, b.sessions, b.today, GymPlan.doneDates(b))?.let { out += it }
        runCatching { replanSuggestion(b) }.onFailure { DebugLog.error("gym replan", it) }.getOrNull()?.let { out += it }
        runCatching { lightSuggestion(ctx, b) }.onFailure { DebugLog.error("gym lighter week", it) }.getOrNull()?.let { out += it }
        return out.filter { !dismissed.getBoolean("gym_dismiss_${it.kind}_${b.today}", false) && !dismissed.getBoolean("gym_dismiss_${it.kind}", false) && it.options.isNotEmpty() }
    }

    /**
     * Compounds are re-planned every day from the last done compound (see [GymPlan.build]); when the calendar's planned gym events no longer match
     * the next three weeks of that plan, this offers the renames. Nothing is written until Apply; Undo puts the names back.
     */
    fun replanSuggestion(b: GymPlan.Built): Gym.Suggestion? {
        if (!b.converted) return null
        val horizon = b.today.plusDays(21)
        val want = b.sessions.filterKeys { !it.isBefore(b.today) && !it.isAfter(horizon) }
        val changes = GymFlow.diff(b, want)
        // only compound-related changes: a day that becomes or stops being a compound
        val dates = changes.mapNotNull { c ->
            when (c) {
                is GymFlow.Change.Rename -> c.date.takeIf { Gym.liftOfEventName(c.oldName) != null || Gym.liftOfEventName(c.newName) != null ||
                    c.oldName.trim() == Gym.TRAVEL_NAME || c.newName.trim() == Gym.TRAVEL_NAME }
                is GymFlow.Change.Create -> null
            }
        }.distinct().sorted()
        if (dates.isEmpty()) return null
        val edits = dates.mapNotNull { d -> want[d]?.let { Gym.Edit(d, it) } }
        val first = edits.first()
        val last = b.hevy.mapNotNull { w -> w.lift?.let { l -> w.date(java.time.ZoneId.systemDefault())?.let { it to l } } }.maxByOrNull { it.first }
        val why = if (edits.any { it.session.travel }) "Travel days have no gym plan: just \"Gym\" at the normal load, do whatever you can. " +
            (if (last == null) "" else "Last compound: ${last.second.label.lowercase()} ${ChronoUnit.DAYS.between(last.first, b.today)} days ago.") else if (last == null) "No compound logged in Hevy yet." else
            "Last compound: ${last.second.label.lowercase()} ${ChronoUnit.DAYS.between(last.first, b.today)} days ago. Compounds are re-planned daily from the last one you did; the compound follows its hard run."
        val travel = edits.filter { it.session.travel }
        val title = if (travel.isNotEmpty()) "Travel days: ${travel.size} gym day${if (travel.size == 1) "" else "s"} become plain Gym?" else if (first.session.kind == Gym.Kind.COMPOUND) "${Gym.dayLabel(first.date)} becomes ${first.session.lift!!.label.lowercase()}?" else "Gym plan changed: ${Gym.dayLabel(first.date)} back to isometric?"
        return Gym.Suggestion("replan|${first.date}|${edits.size}", title, why,
            listOf(Gym.Option(edits.joinToString("; ") { "${Gym.dayLabel(it.date)} ${if (it.session.travel) "→ Gym (travel)" else if (it.session.kind == Gym.Kind.COMPOUND) "→ ${it.session.lift!!.label}" else "→ Isometric"}" }, edits)))
    }

    private fun md(d: LocalDate) = "${d.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }} ${d.dayOfMonth}"

    /**
     * The lighter gym week (signals from Hevy and from running load, see [GymDeload]) or, with fresh legs and no signals, a compound top-set
     * day. Only ever a suggestion: nothing is written until Apply, and Undo puts the events back.
     */
    fun lightSuggestion(ctx: Context, b: GymPlan.Built): Gym.Suggestion? {
        val o = GymDeload.evaluate(GymPlan.deloadInput(ctx, b))
        when (o.kind) {
            GymDeload.Kind.LIGHT -> {
                val from = o.from ?: return null; val to = o.to ?: return null
                // "Keep plan" and "applied" are remembered for the whole week, however the window's first day moves
                if (GymStore.dismissed(ctx, GymDeload.weekKey(from))) return null
                val lw = GymStore.lightWeek(ctx)
                if (lw != null && Gym.weekStart(lw.first) == Gym.weekStart(from)) return null
                val edits = b.sessions.values.filter { it.kind != Gym.Kind.NONE && !it.date.isBefore(maxOf(from, b.today)) && !it.date.isAfter(to) && !it.light }
                    .map { Gym.Edit(it.date, it.copy(light = true, technique = false)) }
                // Nothing to lighten (e.g. compounds are already blocked on these days before a race or TT): no card
                if (edits.isEmpty() || !GymDeload.worthSuggesting(edits.map { it.session })) return null
                val what = GymDeload.changeLines(edits.map { it.session }).joinToString("; ")
                val why = "Why: ${o.plain.ifBlank { "your body is asking for a lighter week" }}\nWhen: ${md(from)}–${md(to)} · ${o.timing}\nWhat: $what"
                return Gym.Suggestion("light|$from|$to", "Lighter gym week ${md(from)}–${md(to)}?", why,
                    listOf(Gym.Option("Lighter sessions on ${edits.size} day${if (edits.size == 1) "" else "s"}", edits)), GymDeload.evidenceLine(o))
            }
            GymDeload.Kind.TOP_SET -> {
                val target = Gym.nextHardDay(b.days, b.sessions, b.today.plusDays(1)) ?: return null
                if (ChronoUnit.DAYS.between(b.today, target) > 7) return null
                val lift = Gym.nextLift(b.sessions.values.filter { it.kind == Gym.Kind.COMPOUND }.groupingBy { it.lift!! }.eachCount())
                return Gym.Suggestion("topset", "Fresh legs: a ${lift.label.lowercase()} top-set day?", o.signals.first() + ". A compound day with a top double after the work sets fits now.",
                    listOf(Gym.Option("${Gym.dayLabel(target)} becomes ${lift.label.lowercase()} (3 work sets, then a top double)", listOf(Gym.Edit(target, Gym.compoundSession(target, lift, b.byDate))))))
            }
            GymDeload.Kind.PUSH -> {
                // A compound not done for 3+ weeks: push, never a lighter week from stale sessions
                val st = o.push.maxByOrNull { it.days } ?: return null
                val target = Gym.nextHardDay(b.days, b.sessions, b.today.plusDays(1)) ?: return null
                if (ChronoUnit.DAYS.between(b.today, target) > 7) return null
                return Gym.Suggestion("push|${st.lift.name}", st.text + "?", "No ${st.lift.label.lowercase()} session in the last ${st.days} days, so older sessions say nothing about fatigue. A compound day with a top double after the work sets fits.",
                    listOf(Gym.Option("${Gym.dayLabel(target)} becomes ${st.lift.label.lowercase()} (3 work sets, then a top double)", listOf(Gym.Edit(target, Gym.compoundSession(target, st.lift, b.byDate))))))
            }
            GymDeload.Kind.NONE -> return null
        }
    }

    private val selected = HashMap<String, Int>()

    /** One suggestion as a card: the options, Apply (with a confirm dialog listing every change) and Keep plan. */
    fun suggestionCard(ui: GymUi, parent: LinearLayout, b: GymPlan.Built, s: Gym.Suggestion, strip: Boolean = false, onChange: () -> Unit) {
        val a = ui.a
        val c = if (strip) LinearLayout(a).apply {
            // inside the Gym · Today card: an amber strip; the why is in that card's ⓘ
            orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = ui.dp(12).toFloat(); setColor(0xFF342C16.toInt()) }
            parent.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(10) })
            isClickable = true
        } else ui.card(parent)
        if (!strip) ui.label(c, "Gym · suggested change", "A change is only written to intervals.icu when you tap Apply and confirm. Events are renamed or added, never deleted; Undo puts them back.")
        ui.text(c, s.title, if (strip) 16f else 20f, GymColors.WARN, bold = true, top = if (strip) 0 else 4)
        if (!strip) ui.text(c, s.why, 13f, GymColors.DIM, top = 2)
        if (s.evidence.isNotBlank()) {
            // The numbers behind the reason: tap ⓘ
            val ev = ui.text(c, s.evidence, 12f, GymColors.FAINT, top = 2)
            ev.visibility = View.GONE
            ui.text(c, "ⓘ The numbers", 12f, GymColors.DIM, top = 6).setOnClickListener { ev.visibility = if (ev.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        }
        val key = "${s.kind}_${b.today}"
        val sel = (selected[key] ?: 0).coerceIn(0, s.options.size - 1)
        if (s.options.size > 1) for ((i, o) in s.options.withIndex()) {
            val r = ui.text(c, "Option ${i + 1} · ${o.title}", 13.5f, if (i == sel) GymColors.TEXT else GymColors.DIM, bold = i == sel, top = 8)
            r.setOnClickListener { selected[key] = i; onChange() }
        } else ui.text(c, s.options[0].title.let { if (it == "Apply") "The next hard day takes this lift." else it }, 13.5f, GymColors.TEXT, top = 8)
        val btnRow = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        val applyBtn = ui.button(btnRow, "Apply in intervals.icu", primary = true) { confirmApply(ui, b, s, s.options[sel], onChange) }
        val keep = ui.button(btnRow, "Keep plan") {
            a.getSharedPreferences("training_widget", Context.MODE_PRIVATE).edit().putBoolean("gym_dismiss_${s.kind}_${b.today}", true).apply()
            if (s.kind.startsWith("light|")) {
                GymStore.dismiss(a, s.kind)
                // remembered for that whole week, so the card does not come back with a shifted window
                runCatching { LocalDate.parse(s.kind.split("|")[1]) }.getOrNull()?.let { GymStore.dismiss(a, GymDeload.weekKey(it)) }
            }
            onChange()
        }
        applyBtn.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f).apply { topMargin = ui.dp(8); marginEnd = ui.dp(6) }
        keep.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { topMargin = ui.dp(8) }
        c.addView(btnRow)
        ui.text(c, if (strip) "Undo from the Gym tab · why: ⓘ above" else "Applied changes can be undone from the Gym tab.", 11.5f, GymColors.FAINT, top = 6)
    }

    fun confirmApply(ui: GymUi, b: GymPlan.Built, s: Gym.Suggestion, o: Gym.Option, onChange: () -> Unit) {
        val desired = LinkedHashMap(b.sessions)
        for (e in o.edits) desired[e.date] = e.session
        val changes = GymFlow.diff(b, desired, o.edits.map { it.date }.toSet())
        runApply(ui, "${s.title}: ${o.title}".take(80), changes) { applied ->
            if (applied) ui.a.getSharedPreferences("training_widget", Context.MODE_PRIVATE).edit().putBoolean("gym_dismiss_${s.kind}_${b.today}", true).apply()
            if (applied) for (e in o.edits) if (e.session.avoid.isNotEmpty()) GymStore.setAvoid(ui.a, e.date, e.session.avoid)
            if (applied && s.kind.startsWith("light|")) s.kind.split("|").let { p -> GymStore.setLightWeek(ui.a, LocalDate.parse(p[1]), LocalDate.parse(p[2])) }
            onChange()
        }
    }

    /** Confirm dialog listing every change; on OK the changes are written on a background thread. */
    fun runApply(ui: GymUi, label: String, changes: List<GymFlow.Change>, done: (Boolean) -> Unit) {
        val a = ui.a
        if (changes.isEmpty()) { ui.toast("Nothing needs to change in intervals.icu"); done(false); return }
        AlertDialog.Builder(a)
            .setTitle("Apply in intervals.icu?")
            .setMessage(LoadImpactUi.message("These changes will be made in your intervals.icu calendar:\n\n" + changes.joinToString("\n") { "• " + GymFlow.describe(it) } +
                "\n\nNothing is deleted. Undo puts renamed events back as they were.", LoadImpactUi.line(a, LoadImpact.fromGym(LoadImpactUi.snapshot(a), changes))))
            .setPositiveButton("Apply") { _, _ ->
                Thread {
                    var ok = true
                    val msg = try { GymFlow.apply(a.applicationContext, label, changes) } catch (e: Exception) { ok = false; if (e is PartialApply) e.message ?: "Stopped part-way" else "Couldn't apply: ${ErrText.shown("GymViews", e)}" }
                    GymSync.refreshAsync(a.applicationContext) { a.runOnUiThread { done(ok) } }
                    a.runOnUiThread { ui.toast(msg) }
                }.start()
            }
            .setNegativeButton("Cancel", null).show()
    }

    /** "How do you feel?": Good / Tired / Something hurts → body part, adjusting the next gym day. Applied only after confirming. */
    fun feelCard(ui: GymUi, parent: LinearLayout, b: GymPlan.Built, onChange: () -> Unit) {
        val next = b.sessions.values.filter { it.kind != Gym.Kind.NONE && !it.date.isBefore(b.today) && !it.date.isAfter(b.today.plusDays(2)) }.minByOrNull { it.date } ?: return
        val c = ui.card(parent)
        ui.label(c, "How do you feel?", "Tell the plan how you feel before ${Gym.dayLabel(next.date)}'s session. Something hurts changes that day only (knee: isometric leg extension / curl only; back: no squat or deadlift; shoulder: no press or bench; calf / Achilles: no calf raises).")
        val row = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(8), 0, 0) }
        val lp = { LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ui.dp(6) } }
        row.addView(ui.chip("😊 Good", false) { ui.toast("Great: the plan stays as it is") }, lp())
        row.addView(ui.chip("😐 Tired", false) {
            val desired = LinkedHashMap(b.sessions)
            if (next.kind == Gym.Kind.COMPOUND) desired[next.date] = next.copy(technique = true)
            runApply(ui, "Tired: ${Gym.dayLabel(next.date)} ${if (next.kind == Gym.Kind.COMPOUND) "technique" else "stays isometric"}", GymFlow.diff(b, desired, setOf(next.date))) { onChange() }
        }, lp())
        c.addView(row)
        ui.text(c, "Tired: a compound day becomes technique (2×3 at about 85%). Something hurts, where?", 12f, GymColors.FAINT, top = 6)
        val parts = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(4), 0, 0) }
        val hs = android.widget.HorizontalScrollView(ui.a).apply { isHorizontalScrollBarEnabled = false }
        for (p in Gym.Body.entries) parts.addView(ui.chip("🤕 " + p.label, false) {
            val s2 = Gym.afterFeel(next, p)
            val desired = LinkedHashMap(b.sessions); desired[next.date] = s2
            runApply(ui, "${p.label.replaceFirstChar { it.uppercase() }} hurts: ${Gym.dayLabel(next.date)} adjusted", GymFlow.diff(b, desired, setOf(next.date))) { ok ->
                if (ok) GymStore.setAvoid(ui.a, next.date, s2.avoid)
                onChange()
            }
        }, lp())
        hs.addView(parts)
        c.addView(hs)
    }

    fun undoCard(ui: GymUi, parent: LinearLayout, onChange: () -> Unit) {
        val u = GymFlow.lastUndo(ui.a) ?: return
        val c = ui.card(parent)
        ui.text(c, "Last change in intervals.icu: ${u.label}", 13f, GymColors.DIM)
        ui.text(c, "${u.renames.size} renamed, ${u.created.size} added (${u.at}). Undo puts them back; only events this app added are removed.", 12f, GymColors.FAINT, top = 2)
        ui.button(c, "Undo") {
            Thread {
                val msg = try { GymFlow.undo(ui.a.applicationContext) } catch (e: Exception) { "Couldn't undo: ${ErrText.shown("GymViews", e)}" }
                GymSync.refreshAsync(ui.a.applicationContext) { ui.a.runOnUiThread { onChange() } }
                ui.a.runOnUiThread { ui.toast(msg) }
            }.start()
        }
    }

    // ---------------------------------------------------------------- the Today card

    /** The gym card for Today: gym chips, the day's session, when to do it, Start in Hevy, Swap to isometric, last time. */
    fun today(a: Activity, col: LinearLayout, onChange: () -> Unit) {
        val ui = GymUi(a)
        if (Prefs.credentials(a) == null) return
        val b = runCatching { GymPlan.build(a) }.getOrNull() ?: return
        val s = GymPlan.calendarSession(b, b.today)
        if (GymSync.stale(a)) GymSync.refreshAsync(a) { a.runOnUiThread { onChange() } }
        val c = ui.card(col)
        val open = { GymDetailActivity.open(a, b.today) }
        c.setOnClickListener { open() }
        val head = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(a).apply { text = "GYM · TODAY"; letterSpacing = 0.08f; setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        for (g in GymHours.GYMS) head.addView(ui.chip(GymHours.Store.name(a, g), GymStore.defaultGym(a) == g) { GymStore.setDefaultGym(a, g); onChange() }.apply { setPadding(ui.dp(10), ui.dp(5), ui.dp(10), ui.dp(5)); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(6) })
        // ⓘ: how to do it, gym hours, and why a plan change is offered (kept off the front so the card stays short)
        val info = ArrayList<String>()
        val sug = suggestions(a, b)
        head.addView(TextView(a).apply {
            text = "ⓘ"; setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f); setPadding(ui.dp(10), 0, ui.dp(2), 0)
            setOnClickListener { AlertDialog.Builder(a).setTitle("Gym today").setMessage(info.joinToString("\n\n")).setPositiveButton("OK", null).show() }
        })
        c.addView(head)
        val hours = runCatching {
            val cfg = GymHours.Store.config(a)
            val gym = GymHours.effectiveGym(cfg, GymStore.defaultGym(a), b.today)
            val h = GymHours.hoursFor(cfg, gym, b.today)
            val now = java.time.LocalTime.now()
            val opens = SessionRules.opensText(now.hour * 60 + now.minute, h.open, h.isClosed)
            cfg.title(gym) + " " + h.text() + (opens?.let { " · $it" } ?: "")
        }.getOrNull()
        hours?.let { info += "Hours: $it" }
        sug.firstOrNull()?.let { info += "Why the plan change: ${it.why}" }
        if (s == null || s.kind == Gym.Kind.NONE) {
            hours?.let { ui.text(c, it, 12.5f, GymColors.FAINT, top = 4) }
            ui.text(c, "No gym today", 22f, GymColors.TEXT, bold = true, top = 4)
            if (SessionRules.offerAddGym(s?.kind, b.gymItems(b.today).isNotEmpty() || b.logged.contains(b.today)))
                ui.button(c, "+ Add gym today") { AddToday.addGym(a, onChange) }
            GymPlan.nextCompound(b)?.let { ui.text(c, it, 13f, GymColors.DIM, top = 2) }
            b.sessions.values.filter { it.kind == Gym.Kind.COMPOUND && it.date.isAfter(b.today) }.minByOrNull { it.date }?.let { n ->
                val p = GymPlan.workPlanFor(b, n).let { if (n.technique) Gym.techniquePlan(it) else it }
                ui.text(c, SessionRules.compoundPreview(n.lift!!.main, p.text, n.technique, n.capRpe8), 12.5f, GymColors.FAINT, top = 2)
            }
            ui.text(c, Gym.streakText(thisWeekCount(b), Gym.streakWeeks(GymPlan.doneDates(b), b.today)), 12f, GymColors.FAINT, top = 4)
            if (sug.isNotEmpty()) suggestionCard(ui, c, b, sug.first(), strip = true, onChange = onChange)
            return
        }
        val done = GymStore.isDone(a, b.today) || b.logged.contains(b.today)
        if (s.kind == Gym.Kind.COMPOUND) {
            ui.text(c, "Compound · ${s.lift!!.label}" + if (done) "  ✓" else "", 17f, GymColors.TEXT, bold = true, top = 4)
            val p = GymPlan.workPlanFor(b, s).let { if (s.technique) Gym.techniquePlan(it) else it }
            ui.text(c, "${s.lift!!.main} ${p.text}" + (if (s.technique) " · technique" else "") + (if (s.capRpe8) " · cap RPE 8" else "") + " · 25 min", 13.5f, GymColors.DIM, top = 2)
        } else {
            ui.text(c, (if (s.travel) "Gym · travel day" else "Isometric · 25 min") + if (done) "  ✓" else "", 17f, GymColors.TEXT, bold = true, top = 4)
            info.add(0, if (s.travel) "Travel day: no plan, whatever gym you can find, about 25 min." else "How: machines in priority order, 2×12 then holds · ${GymStore.defaultGymName(a)} · 25 min")
        }
        val run = b.byDate[b.today]?.run
        val after = GymPlan.afterRunMin(b, b.today)
        ui.text(c, "🏃 ${run?.label ?: "Rest"}  ·  " + (if (after != null) "after your run, from about ${GymPlan.hhmm(after)}" else "after your run") + (hours?.let { " · $it" } ?: ""),
            12.5f, GymColors.FAINT, top = 3)
        val lastNext = listOfNotNull(GymPlan.lastTime(b, s), if (s.kind == Gym.Kind.ISO) GymPlan.nextCompound(b) else null)
        if (lastNext.isNotEmpty()) ui.text(c, lastNext.joinToString(" · "), 12.5f, GymColors.GOOD, top = 3)
        // the gym logger: a workout in progress, or today's finished one
        val logged = GymLogStore.todayDone(a)
        if (GymLogStore.hasLive(a)) ui.smallButtons(c, listOf(Triple("Workout in progress · Resume", true) { GymLogActivity.open(a, null, null, false) }))
        else if (logged != null) ui.text(c, "Gym done · ${GymLogCalc.titleFromEventName(logged.title)} · ${(logged.seconds + 30) / 60} min", 12.5f, GymColors.GOOD, top = 3)
        if (!done && !GymLogStore.hasLive(a)) {
            val start: () -> Unit = { GymDetailActivity.startInHevy(ui, b, s) }
            val swap: () -> Unit = { GymDetailActivity.swapToIso(ui, b, s) { onChange() } }
            // ▶ Start here: today's planned gym event picks the routine (its hevy-routine line or name); the app's own routine as a hint
            val here: () -> Unit = { GymLogActivity.open(a, null, null, false, hint = GymStore.routineIds(a)[GymPlan.routineTitle(a, s)]) }
            ui.smallButtons(c, listOfNotNull(Triple("▶ Start in Hevy", true, start), Triple("▶ Start here", false, here),
                if (s.kind == Gym.Kind.COMPOUND) Triple("Swap to isometric", false, swap) else null))
        }
        ui.text(c, Gym.streakText(thisWeekCount(b), Gym.streakWeeks(GymPlan.doneDates(b), b.today)), 12f, GymColors.FAINT, top = 6)
        if (sug.isNotEmpty()) suggestionCard(ui, c, b, sug.first(), strip = true, onChange = onChange)
    }

    fun thisWeekCount(b: GymPlan.Built): Int = Gym.weeklyCounts(GymPlan.doneDates(b))[Gym.weekStart(b.today)] ?: 0
}

/** Three standards (Novice / Intermediate / Advanced) on one bar with the current e1RM marker. */
class StandardsView(ctx: Context, private val e1rm: Double, private val n: Double, private val i: Double, private val adv: Double) : View(ctx) {
    private val d = resources.displayMetrics.density
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (52 * d).roundToInt())

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val top = adv * 1.1
        fun x(v: Double) = (v / top).coerceIn(0.0, 1.0).toFloat() * w
        val ty = 22 * d; val th = 8 * d
        c.drawRoundRect(RectF(0f, ty, w, ty + th), th / 2, th / 2, paint(GymColors.TRACK))
        c.drawRoundRect(RectF(0f, ty, x(e1rm), ty + th), th / 2, th / 2, paint((GymColors.GOOD and 0x00FFFFFF) or 0x99000000.toInt()))
        for ((v, t) in listOf(n to "Novice", i to "Interm.", adv to "Adv.")) {
            c.drawRect(x(v) - d, ty - 4 * d, x(v) + d, ty + th + 4 * d, paint(GymColors.DIM))
            c.drawText("$t ${Gym.n1(Math.rint(v))}", x(v), 48 * d, paint(GymColors.FAINT, 10f, d, if (v == adv) Paint.Align.RIGHT else Paint.Align.CENTER))
        }
        c.drawRoundRect(RectF(x(e1rm) - 1.5f * d, ty - 7 * d, x(e1rm) + 1.5f * d, ty + th + 7 * d), d, d, paint(0xFFFFFFFF.toInt()))
        c.drawText("you ${Gym.n1(Math.rint(e1rm))}", min(x(e1rm), w - 30 * d), 12 * d, paint(0xFFFFFFFF.toInt(), 10.5f, d, Paint.Align.CENTER))
    }
}

/** The two one-time setups from Settings → Gym. Each shows everything it will change and only writes after the confirm dialog. */
object GymSetup {
    /** intervals.icu: rename the planned gym events and add the missing compound days. */
    fun convert(ui: GymUi, say: (String) -> Unit) {
        val a = ui.a
        if (Prefs.credentials(a) == null) { say("Connect intervals.icu first."); return }
        say("Reading your calendar…")
        Thread {
            val result = try {
                if (GymStore.itemsAt(a) == 0L || GymStore.items(a).isEmpty()) GymSync.refresh(a.applicationContext)
                val b = GymPlan.build(a)
                GymFlow.conversion(b)
            } catch (e: Exception) { a.runOnUiThread { say("Couldn't read the calendar: ${ErrText.shown("GymViews", e)}") }; return@Thread }
            a.runOnUiThread {
                if (result.isEmpty()) { say("Nothing to convert: your gym events already follow the plan."); return@runOnUiThread }
                say("${result.count { it is GymFlow.Change.Rename }} to rename, ${result.count { it is GymFlow.Change.Create }} to add. Confirm to apply.")
                GymCards.runApply(ui, "One-time conversion", result) { ok -> say(if (ok) "✓ Converted. Undo is on the Gym tab." else "Not applied.") }
            }
        }.start()
    }

    /** Hevy: the folder "Current" and its six routines. */
    fun hevy(ui: GymUi, say: (String) -> Unit) {
        val a = ui.a
        val key = SecureKey.loadHevy(a)
        if (key == null) { say("Save your Hevy key first."); return }
        say("Reading your Hevy exercises and routines (nothing is written yet)…")
        Thread {
            val api = HevyApi(key)
            val setup = try {
                if (GymStore.hevyAt(a) == 0L) GymSync.refresh(a.applicationContext)
                val b = GymPlan.build(a)
                GymHevy.planSetup(a, api, b.targets)
            } catch (e: Exception) { a.runOnUiThread { say("Couldn't read Hevy: ${ErrText.shown("GymViews", e)}") }; return@Thread }
            a.runOnUiThread {
                if (setup.specs.isEmpty()) { say("All routines already exist."); return@runOnUiThread }
                val body = "These will be created in Hevy:\n\n• Folder \"Current\" (new folders go to the top)\n" +
                    setup.specs.joinToString("\n") { "• ${it.title} (${it.exercises.size} exercises)" } +
                    (if (setup.notes.isEmpty()) "" else "\n\n" + setup.notes.joinToString("\n")) +
                    "\n\nYour logged workouts and your own routines are not changed."
                AlertDialog.Builder(a).setTitle("Set up Hevy routines?").setMessage(body)
                    .setPositiveButton("Create") { _, _ ->
                        say("Creating…")
                        Thread {
                            val m = try { GymHevy.runSetup(a.applicationContext, api, setup) } catch (e: Exception) { "Couldn't finish: ${ErrText.shown("GymViews", e)}" }
                            a.runOnUiThread { say(m) }
                        }.start()
                    }.setNegativeButton("Cancel", null).show()
            }
        }.start()
    }
}
