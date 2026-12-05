package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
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
object OverloadState { var metric = GymOverload.Metric.VOLUME }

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

    fun of(d: GymOverload.Dot) = when (d) { GymOverload.Dot.GREEN -> GymColors.GOOD; GymOverload.Dot.AMBER -> GymColors.WARN; GymOverload.Dot.GREY -> SET_GREY }
    fun text(d: GymOverload.Dot) = when (d) { GymOverload.Dot.GREEN -> GymColors.GOOD; GymOverload.Dot.AMBER -> GymColors.WARN; GymOverload.Dot.GREY -> GymColors.DIM }
    fun of(l: GymOverload.Level) = when (l) { GymOverload.Level.GOOD -> GymColors.GOOD; GymOverload.Level.LOW -> GymColors.WARN; GymOverload.Level.RED -> GymColors.BAD }
}

/** Volume and work sets over the last sessions: two lines, each scaled to its own range, the newest session's dots at the right end. */
class TwoLineChartView(ctx: Context, private val labels: List<String>, private val a: List<Double>, private val b: List<Double>) : View(ctx) {
    private val d = resources.displayMetrics.density
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (126 * d).roundToInt())

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val x0 = 14 * d; val x1 = w - 14 * d; val top = 34 * d; val bot = 92 * d
        c.drawCircle(x0 + 6 * d, 11 * d, 5 * d, pt(OverloadColors.VOLUME)); c.drawText("volume", x0 + 16 * d, 15 * d, pt(OverloadColors.VOLUME, 12.5f, d))
        c.drawCircle(x0 + 100 * d, 11 * d, 5 * d, pt(GymColors.GOOD)); c.drawText("work sets", x0 + 110 * d, 15 * d, pt(GymColors.GOOD, 12.5f, d))
        val n = labels.size
        if (n == 0) return
        fun x(i: Int) = if (n == 1) x1 else x0 + (x1 - x0) * i / (n - 1)
        fun line(v: List<Double>, color: Int) {
            if (v.isEmpty()) return
            val lo = v.min(); val hi = max(v.max(), lo + 1e-6)
            fun y(q: Double) = bot - (0.06f + 0.88f * ((q - lo) / (hi - lo)).toFloat()) * (bot - top)
            val p = Path()
            for ((i, q) in v.withIndex()) if (i == 0) p.moveTo(x(i), y(q)) else p.lineTo(x(i), y(q))
            c.drawPath(p, pt(color).apply { style = Paint.Style.STROKE; strokeWidth = 2.4f * d; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND })
            c.drawCircle(x(v.size - 1), y(v.last()), 6 * d, pt(color))
        }
        line(b, GymColors.GOOD); line(a, OverloadColors.VOLUME)
        val t = pt(GymColors.FAINT, 11.5f, d, Paint.Align.CENTER)
        for ((i, l) in labels.withIndex()) c.drawText(l, x(i), 112 * d, t)
    }
}

/** One exercise: the top work-set weight over recent sessions, then today's dot on whiskers showing today's expected range. */
class ExLineView(ctx: Context, private val points: List<Double>, private val today: Double, private val lo: Double?, private val hi: Double?, private val color: Int) : View(ctx) {
    private val d = resources.displayMetrics.density
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (74 * d).roundToInt())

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

/** Plain bars with labels under them; the newest bar is the bright one. */
class BarsView(ctx: Context, private val labels: List<String>, private val values: List<Double>, private val dim: Int, private val bright: Int) : View(ctx) {
    private val d = resources.displayMetrics.density
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (88 * d).roundToInt())

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val n = values.size
        if (n == 0) return
        val slot = w / n; val bw = slot * 0.74f
        val mx = max(values.max(), 1e-6); val top = 4 * d; val bot = 68 * d
        val t = pt(GymColors.FAINT, 11.5f, d, Paint.Align.CENTER)
        for (i in 0 until n) {
            val cx = slot * (i + 0.5f)
            val h = max(2 * d, (values[i] / mx).toFloat() * (bot - top))
            c.drawRoundRect(RectF(cx - bw / 2, bot - h, cx + bw / 2, bot), 4 * d, 4 * d, pt(if (i == n - 1) bright else dim))
            c.drawText(labels[i], cx, 84 * d, t)
        }
    }
}

/** Work sets per week for each muscle group against its aim (the white mark). Green from 75% of the aim, amber from 50%, red under half. */
class MuscleBarsView(ctx: Context, private val rows: List<GymOverload.MuscleRow>) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val rowH get() = 38 * d
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (rows.size * rowH).roundToInt())

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val x0 = 108 * d; val x1 = w - 46 * d; val bh = 12 * d
        val nameP = pt(GymColors.TEXT, 14.5f, d); val valP = pt(GymColors.DIM, 13.5f, d, Paint.Align.RIGHT)
        val scale = 1.4 // the aim sits at 1/1.4 of the track
        for ((i, r) in rows.withIndex()) {
            val cy = rowH * i + rowH / 2
            c.drawText(r.group.label, 0f, cy + 5 * d, nameP)
            c.drawRoundRect(RectF(x0, cy - bh / 2, x1, cy + bh / 2), bh / 2, bh / 2, pt(GymColors.TRACK))
            val frac = (r.ratio / scale).coerceIn(0.0, 1.0).toFloat()
            if (frac > 0) c.drawRoundRect(RectF(x0, cy - bh / 2, x0 + max(bh, (x1 - x0) * frac), cy + bh / 2), bh / 2, bh / 2, pt(OverloadColors.of(r.level)))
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
        ui.label(c, heading, "Overloaded = heavier, or more reps at the same weight, than the last time you did the exercise, with the top set at RPE ${Gym.n1(GymOverload.RPE_CAP)} or easier (or no RPE logged). A heavier top set at a harder RPE is amber and does not count. Volume is sets × reps × weight over work sets only: warm-ups and iso holds are left out. The lines are the last 8 sessions, each scaled to its own range.")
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
        val last = if (idx >= 0) stats.subList(max(0, idx - 7), idx + 1) else stats.takeLast(8)
        if (last.size >= 2) {
            ui.addView(c, TwoLineChartView(a, last.map { it.date.dayOfMonth.toString() }, last.map { it.volume }, last.map { it.work.toDouble() }), top = 2)
            ui.text(c, "Last ${last.size} sessions", 13f, GymColors.FAINT, top = 0)
        }
    }

    // ---------------------------------------------------------------- Each exercise

    private fun exercisesCard(col: LinearLayout, results: List<GymOverload.ExResult>) {
        val c = ui.card(col)
        ui.label(c, "Each exercise · today vs your trend", "The line is the top work-set weight in recent sessions. Today's dot sits on whiskers showing today's expected range: last time's top weight up to the target from the progression rules (big leg machines by the RIR table, other exercises by double progression to 10 reps, compounds by the planned weight). Dot colour: green = at or above the range with RPE ${Gym.n1(GymOverload.RPE_CAP)} or easier (or no RPE logged); amber = heavier but RPE over that; grey = held or inside the range. Being over target is never bad by itself. Tiles: grey = warm-up, coloured = work set, ◆ = iso hold (no range, no bar). A compound shows its top set and training max under the tiles.")
        if (results.isEmpty()) { ui.text(c, "No exercises logged", 13f, GymColors.FAINT, top = 6); return }
        for ((i, r) in results.withIndex()) {
            val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, ui.dp(12), 0, ui.dp(8)) }
            c.addView(View(a).apply { setBackgroundColor(GymColors.TRACK) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { topMargin = ui.dp(if (i == 0) 8 else 4) })
            c.addView(box)
            exercise(box, r)
        }
        ui.text(c, "Whisker = today's expected range · dot colour = weight vs range + RPE · tiles: grey warm-up, coloured work set, ◆ hold", 12.5f, GymColors.FAINT, top = 4)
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
        val head = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(a).apply { text = "TRENDS"; letterSpacing = 0.08f; setTextColor(GymColors.DIM); textSize = 11f }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val chips = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        head.addView(chips)
        c.addView(head)
        val body = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        c.addView(body)
        val stats = GymOverload.stats(b.hevy, zone)
        val today = LocalDate.now()
        fun fill() {
            chips.removeAllViews()
            for (m in GymOverload.Metric.entries) chips.addView(ui.chip(m.label, m == metric) { metric = m; fill() },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(6) })
            body.removeAllViews()
            val wk = GymOverload.weekly(stats, today, metric)
            ui.text(body, "Weekly", 15f, GymColors.DIM, top = 6)
            ui.addView(body, BarsView(a, wk.map { it.label }, wk.map { it.value }, OverloadColors.WEEK_DIM, OverloadColors.VOLUME), top = 4)
            val mo = GymOverload.monthly(stats, today, metric)
            ui.text(body, "Monthly", 15f, GymColors.DIM, top = 6)
            ui.addView(body, BarsView(a, mo.map { it.label }, mo.map { it.value }, OverloadColors.MONTH_DIM, GymColors.GOOD), top = 4)
            val unit = when (metric) { GymOverload.Metric.VOLUME -> "volume in lb"; GymOverload.Metric.WORK -> "work sets"; GymOverload.Metric.HOLDS -> "iso holds" }
            val cur = mo.last().value
            ui.text(body, "${today.month.getDisplayName(java.time.format.TextStyle.FULL, Locale.US)} so far: " +
                (if (metric == GymOverload.Metric.VOLUME) lb(cur) else "${cur.roundToInt()}") + " · bars show $unit · tap a chip to switch", 13f, GymColors.FAINT, top = 2)
        }
        fill()
    }

    // ---------------------------------------------------------------- Muscle groups

    private fun muscleCard(col: LinearLayout) {
        val c = ui.card(col)
        val p = GymOverload.period(LocalDate.now())
        val t = GymOverload.tally(b.hevy, p.from, p.to, GymStore.muscles(a), zone)
        val rows = GymOverload.muscleRows(t, p, GymStore.muscleAims(a))
        ui.label(c, "Muscle groups · ${p.label} · work sets / week vs aim", "Work sets per week in ${p.label} for each muscle group, against an aim you can change in Settings → Gym. Exercises are mapped by the primary muscle of the Hevy exercise (built-in table when Hevy has none). Warm-ups and iso holds are not counted. Green from 75% of the aim, amber from 50%, red under half. The white mark is the aim.")
        ui.addView(c, MuscleBarsView(a, rows), top = 8)
        val lag = GymOverload.lagging(rows, t, p)
        if (lag == null) ui.text(c, "Every group is at 75% of its aim or better", 15f, GymColors.GOOD, top = 8)
        else {
            ui.text(c, "Lagging: ${lag.row.group.label} ${lag.row.shown} of ${lag.row.aim} sets/week", 19f, OverloadColors.of(lag.row.level), top = 12)
            ui.text(c, "Add ${lag.addPerSession} ${lag.exercise} set${if (lag.addPerSession == 1) "" else "s"} to each gym session → ${lag.resultPerWeek}/week", 15f, GymColors.DIM, top = 3)
        }
    }
}
