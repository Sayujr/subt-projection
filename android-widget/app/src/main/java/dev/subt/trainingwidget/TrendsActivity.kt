package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import java.time.LocalDate

/** More › Trends: week load against the plan with pace lines, steps against 20k, run miles per month, bests. Read only. */
class TrendsActivity : Activity() {
    companion object {
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, TrendsActivity::class.java).apply { if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        const val STEPS_TARGET = 20_000
        val PACE_COLORS = mapOf("Last 3 days" to 0xFF3DD68C.toInt(), "This week" to 0xFF4EA1FF.toInt(), "Last 4 weeks" to 0xFF9AA3B2.toInt())
    }

    private lateinit var col: LinearLayout
    private lateinit var ui: GymUi
    private var data: Pair<Map<LocalDate, Double>, Map<LocalDate, Double>>? = null
    private var error: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col); setContentView(sv)
        render()
        val creds = Prefs.credentials(this) ?: return
        Thread {
            val today = LocalDate.now()
            val r = runCatching { IcuApi(creds).fetchTrend(today.withDayOfMonth(1).minusMonths(7).minusDays(35), today) }
            runOnUiThread { r.onSuccess { data = it }.onFailure { error = it.message ?: it.javaClass.simpleName }; if (!isFinishing) render() }
        }.start()
    }

    private fun render() {
        col.removeAllViews()
        ui.header(col, "Trends", "intervals.icu load and distance · steps")
        ui.text(col, "Running mechanics ›", 14f, GymColors.LINK).apply { setPadding(0, 0, 0, ui.dp(8)); setOnClickListener { MechanicsActivity.open(this@TrendsActivity) } }
        val d = data
        if (d == null) { ui.text(col, error?.let { "Couldn't read intervals.icu: $it" } ?: "Reading intervals.icu…", 14f, if (error != null) GymColors.BAD else GymColors.DIM, top = 8); stepsCard(); return }
        val (loads, runs) = d
        val today = LocalDate.now()
        val s = Prefs.snapshot(this)
        val plannedLeft = s?.week?.filter { it.status != WorkoutStatus.DONE && it.date >= today.toString() }?.sumOf { (it.plannedLoad.takeIf { p -> p > 0 } ?: it.load).toDouble() }
        val week = Trends.week(loads, today, plannedLeft)
        weekCard(week)
        stepsCard()
        val months = Trends.months(runs, today)
        monthsCard(months, today)
        val bests = Trends.bests(Trends.weekTotals(loads, today).takeLast(26), months) + listOfNotNull(cpLine())
        if (bests.isNotEmpty()) {
            val c = ui.card(col); ui.label(c, "Bests")
            bests.forEach { ui.text(c, it, 14f, if (it.startsWith("★")) GymColors.WARN else GymColors.DIM, top = 6) }
        }
    }

    private fun cpLine(): String? {
        val p = PowerModel.now(this) ?: return null
        val ago = p.cp6wAgo ?: return null
        val diff = (p.cp - ago).toInt()
        return when {
            diff > 0 -> "★ CP ${p.cp.toInt()} W · up $diff W in 6 weeks"
            diff == 0 -> "CP ${p.cp.toInt()} W · same as 6 weeks ago"
            else -> "CP ${p.cp.toInt()} W · ${-diff} W under 6 weeks ago"
        }
    }

    private fun weekCard(w: Trends.Week) {
        Trends.verdict(w)?.let { (t, good) ->
            val c = ui.card(col)
            c.background = GradientDrawable().apply { cornerRadius = ui.dpf(14f); setColor(if (good) 0xFF173826.toInt() else 0xFF3A3118.toInt()) }
            ui.text(c, t, 15f, if (good) GymColors.GOOD else GymColors.WARN)
        }
        val c = ui.card(col)
        ui.label(c, "Week load · Mon–Sun", "White: intervals.icu's load done so far. Dashed: where each recent rate would take the week by Sunday. Green line: your planned week (done + planned left).",
            right = "${w.done.toInt()}${w.plan?.let { " / ${it.toInt()}" } ?: ""}")
        c.addView(WeekChart(this, w), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(200)))
        val legend = w.paces.joinToString("   ") { "– – ${it.label} ${it.endsAt.toInt()}" }
        if (legend.isNotEmpty()) ui.text(c, legend, 12f, GymColors.DIM, top = 6)
    }

    private fun stepsCard() {
        val steps = StepsStore.all(this)
        if (steps.isEmpty()) return
        val today = LocalDate.now()
        val (avg, left, need) = Trends.stepsWeek(steps, today, STEPS_TARGET)
        val c = ui.card(col)
        ui.label(c, "Steps · week average", "This week's Mon–Sun average from intervals.icu steps, and the 7-day average over the last 8 weeks against 20k.", right = "${Steps.fmt(avg)} / 20k")
        ui.text(c, when {
            avg >= STEPS_TARGET -> "✓ on 20k this week"
            need != null -> "${Steps.fmt(need)} a day for the $left day${if (left == 1) "" else "s"} left gets you to 20k"
            else -> "Week done at ${Steps.fmt(avg)}"
        }, 14f, if (avg >= STEPS_TARGET) GymColors.GOOD else GymColors.TEXT, top = 4)
        val roll = Trends.stepsRolling(steps, today)
        if (roll.size >= 2) c.addView(StepsChart(this, roll, STEPS_TARGET), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(120)).apply { topMargin = ui.dp(8) })
    }

    private fun monthsCard(months: List<Trends.Month>, today: LocalDate) {
        val c = ui.card(col)
        val cur = months.last()
        val pace = Trends.monthPace(cur, today)
        ui.label(c, "Run distance · months", "intervals.icu run distance per month. ★ best month shown. Dashed: this month at its pace so far.",
            right = Trends.miKm(cur.meters))
        c.addView(MonthsChart(this, months, pace), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(160)))
        if (pace != null) ui.text(c, "At this pace: ${Trends.miKm(pace)} this month", 12.5f, GymColors.DIM, top = 6)
    }

    // ---------------------------------------------------------------- charts

    private abstract class Chart(ctx: Context) : View(ctx) {
        val dp = ctx.resources.displayMetrics.density
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f * dp; color = GymColors.FAINT }
        fun dash(c: Canvas, x0: Float, y0: Float, x1: Float, y1: Float, color: Int, w: Float = 2f) {
            p.style = Paint.Style.STROKE; p.color = color; p.strokeWidth = w * dp; p.pathEffect = DashPathEffect(floatArrayOf(6 * dp, 4 * dp), 0f)
            c.drawLine(x0, y0, x1, y1, p); p.pathEffect = null
        }
        /** "Mon 3 Nov" for a scrub label. */
        fun day(d: LocalDate) = "${d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.US)} ${d.dayOfMonth} ${d.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.US)}"
    }

    private class WeekChart(ctx: Context, val w: Trends.Week) : Chart(ctx) {
        init { Scrubber.attach(this, hold = true) { x, _ -> scrub(x) } }

        /** Hold and slide: the day, load done by then (or where each pace line gets to), and the plan. */
        private fun scrub(xf: Float): Scrubber.Info? {
            if (width <= 0) return null
            val left = 34 * dp; val right = width - 8 * dp; val top = 14 * dp; val bottom = height - 20 * dp
            val max = (listOfNotNull(w.plan, w.done) + w.paces.map { it.endsAt }).maxOrNull()?.coerceAtLeast(10.0) ?: 10.0
            fun x(i: Int) = left + (right - left) * i / 6f
            fun y(v: Double) = (bottom - (bottom - top) * v / (max * 1.08)).toFloat()
            val i = Scrubber.nearest(xf, 7, left, right)
            val n = w.cumulative.size - 1
            val dots = ArrayList<Scrubber.Dot>(); val lines = mutableListOf(Scrubber.Line(day(w.monday.plusDays(i.toLong()))))
            if (i <= n) w.cumulative.getOrNull(i)?.let { v -> dots += Scrubber.Dot(y(v), GymColors.TEXT); lines += Scrubber.Line("Load done ${v.toInt()}", GymColors.TEXT) }
            if (i >= n && n < 6) for (pc in w.paces) {
                val v = w.done + (pc.endsAt - w.done) * (i - n) / (6 - n).toDouble()
                val col = PACE_COLORS[pc.label] ?: GymColors.GREY
                dots += Scrubber.Dot(y(v), col); lines += Scrubber.Line("${pc.label} pace ${v.toInt()}", col)
            }
            w.plan?.let { dots += Scrubber.Dot(y(it), GymColors.GOOD); lines += Scrubber.Line("Plan ${it.toInt()}", GymColors.GOOD) }
            return Scrubber.Info(x(i), dots, lines)
        }

        override fun onDraw(c: Canvas) {
            val left = 34 * dp; val right = width - 8 * dp; val top = 14 * dp; val bottom = height - 20 * dp
            val max = (listOfNotNull(w.plan, w.done) + w.paces.map { it.endsAt }).maxOrNull()?.coerceAtLeast(10.0) ?: 10.0
            fun x(i: Int) = left + (right - left) * i / 6f
            fun y(v: Double) = (bottom - (bottom - top) * v / (max * 1.08)).toFloat()
            p.style = Paint.Style.STROKE; p.strokeWidth = dp; p.color = GymColors.TRACK
            c.drawLine(left, bottom, right, bottom, p)
            c.drawText("0", 4 * dp, bottom + 4 * dp, t)
            w.plan?.let { dash(c, left, y(it), right, y(it), GymColors.GOOD, 1.5f); c.drawText("Plan ${it.toInt()}", left + 4 * dp, y(it) - 4 * dp, t.apply { color = GymColors.GOOD }); t.color = GymColors.FAINT }
            val n = w.cumulative.size - 1
            for (pc in w.paces) dash(c, x(n), y(w.done), x(6), y(pc.endsAt), PACE_COLORS[pc.label] ?: GymColors.GREY)
            val path = Path(); w.cumulative.forEachIndexed { i, v -> if (i == 0) path.moveTo(x(i), y(v)) else path.lineTo(x(i), y(v)) }
            p.style = Paint.Style.STROKE; p.color = GymColors.TEXT; p.strokeWidth = 2.5f * dp; c.drawPath(path, p)
            p.style = Paint.Style.FILL; w.cumulative.forEachIndexed { i, v -> c.drawCircle(x(i), y(v), 3.5f * dp, p) }
            listOf("M", "T", "W", "T", "F", "S", "S").forEachIndexed { i, s ->
                t.color = if (i == n) GymColors.TEXT else GymColors.FAINT; c.drawText(s, x(i) - 3 * dp, height - 4 * dp, t)
            }
            t.color = GymColors.FAINT
        }
    }

    private class StepsChart(ctx: Context, val pts: List<Pair<LocalDate, Int>>, val target: Int) : Chart(ctx) {
        init { Scrubber.attach(this, hold = true) { x, _ -> scrub(x) } }

        /** Hold and slide: the day and its 7-day average. */
        private fun scrub(xf: Float): Scrubber.Info? {
            if (pts.isEmpty() || width <= 0) return null
            val left = 8 * dp; val right = width - 8 * dp; val top = 12 * dp; val bottom = height - 8 * dp
            val max = maxOf(target, pts.maxOf { it.second }) * 1.08
            fun y(v: Int) = (bottom - (bottom - top) * v / max).toFloat()
            val i = Scrubber.nearest(xf, pts.size, left, right)
            val (d, v) = pts[i]
            return Scrubber.Info(left + (right - left) * i / (pts.size - 1).coerceAtLeast(1), listOf(Scrubber.Dot(y(v), GymColors.LINK)),
                listOf(Scrubber.Line(day(d)), Scrubber.Line("${Steps.fmt(v)} steps a day (7-day average)", GymColors.LINK)))
        }

        override fun onDraw(c: Canvas) {
            val left = 8 * dp; val right = width - 8 * dp; val top = 12 * dp; val bottom = height - 8 * dp
            val max = maxOf(target, pts.maxOf { it.second }) * 1.08
            fun x(i: Int) = left + (right - left) * i / (pts.size - 1).coerceAtLeast(1)
            fun y(v: Int) = (bottom - (bottom - top) * v / max).toFloat()
            dash(c, left, y(target), right, y(target), GymColors.GOOD, 1.5f)
            c.drawText("20k", right - 24 * dp, y(target) - 4 * dp, t)
            val path = Path(); pts.forEachIndexed { i, (_, v) -> if (i == 0) path.moveTo(x(i), y(v)) else path.lineTo(x(i), y(v)) }
            p.style = Paint.Style.STROKE; p.color = GymColors.LINK; p.strokeWidth = 2f * dp; c.drawPath(path, p)
        }
    }

    private class MonthsChart(ctx: Context, val months: List<Trends.Month>, val pace: Double?) : Chart(ctx) {
        init { Scrubber.attach(this, hold = true) { x, _ -> scrub(x) } }

        /** Hold and slide: the month and its run distance (this month: so far, and at its pace). */
        private fun scrub(xf: Float): Scrubber.Info? {
            if (months.isEmpty() || width <= 0) return null
            val slot = width / months.size.toFloat()
            val i = (xf / slot).toInt().coerceIn(0, months.lastIndex)
            val m = months[i]
            val best = months.filter { !it.partial }.maxByOrNull { it.meters }
            val name = "${m.ym.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.US)} ${m.ym.year}" + if (m == best && m.meters > 0) " ★" else ""
            val lines = mutableListOf(Scrubber.Line(name), Scrubber.Line(Trends.miKm(m.meters) + if (m.partial) " so far" else "", if (m.partial) 0xFF52709E.toInt() else GymColors.LINK))
            if (m.partial && pace != null) lines += Scrubber.Line("At this pace ${Trends.miKm(pace)}", GymColors.GOOD)
            return Scrubber.Info(i * slot + slot / 2, emptyList(), lines)
        }

        override fun onDraw(c: Canvas) {
            val bottom = height - 18 * dp; val top = 18 * dp
            val max = (months.map { it.meters } + listOfNotNull(pace)).maxOrNull()?.takeIf { it > 0 }?.times(1.1) ?: return
            val slot = width / months.size.toFloat(); val bw = slot * 0.62f
            val best = months.filter { !it.partial }.maxByOrNull { it.meters }
            months.forEachIndexed { i, m ->
                val x0 = i * slot + (slot - bw) / 2
                val h = ((bottom - top) * m.meters / max).toFloat()
                p.style = Paint.Style.FILL; p.color = if (m.partial) 0xFF52709E.toInt() else GymColors.LINK
                c.drawRoundRect(x0, bottom - h, x0 + bw, bottom, 4 * dp, 4 * dp, p)
                c.drawText(m.ym.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }, x0 + bw / 2 - 9 * dp, height - 3 * dp, t)
                if (m == best && m.meters > 0) { t.color = GymColors.WARN; c.drawText("★", x0 + bw / 2 - 4 * dp, bottom - h - 4 * dp, t); t.color = GymColors.FAINT }
                if (m.partial && pace != null) { val py = (bottom - (bottom - top) * pace / max).toFloat(); dash(c, x0, py, x0 + bw, py, GymColors.GOOD) }
            }
        }
    }
}
