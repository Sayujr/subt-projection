package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** SubT tab › Goal: when sub-3 is likely, how fast each sign moves against how fast it has to, the CP path, the weekly work and race times. */
object GoalPage {
    private val FULL = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
    private var asked = 0L

    fun tone(s: GoalMath.State): Int = when (s) { GoalMath.State.THERE, GoalMath.State.ON -> GymColors.GOOD; GoalMath.State.BEHIND -> GymColors.WARN; GoalMath.State.STALLED -> GymColors.BAD; GoalMath.State.UNKNOWN -> GymColors.DIM }

    /** The plan of the coming weeks, when this phone doesn't have it yet (the same read the Reports page does). */
    private fun fetch(a: Activity, again: () -> Unit) {
        val s = Report.span(Report.Kind.MONTH, LocalDate.now())
        if (System.currentTimeMillis() - asked < 30 * 60_000L || Prefs.credentials(a) == null || !ReportData.missing(a, s)) return
        asked = System.currentTimeMillis(); val app = a.applicationContext
        Thread { runCatching { ReportData.load(app, s, false) {} }.onFailure { DebugLog.error("goal page: plan not read", it) }; a.runOnUiThread { if (!a.isFinishing) again() } }.start()
    }

    fun draw(a: Activity, col: LinearLayout, again: () -> Unit, raceTimes: (LinearLayout) -> Unit) {
        val ui = GymUi(a); val g = GoalData.of(a)
        if (g == null) { ui.text(ui.card(col), "Loading SubT data…", 16f); return }
        fetch(a, again)
        head(ui, col, g, again); rates(ui, col, g); cp(ui, col, g); val w = work(ui, col, g, again); races(ui, col, g, raceTimes); closer(ui, col, g, w)
    }

    private fun head(ui: GymUi, col: LinearLayout, g: GoalData.Goal, again: () -> Unit) {
        val c = ui.card(col); val l = g.likely
        ui.label(c, "Sub-3 marathon", "The likely month is the Sub-3 forecast page's: your SubT pace now, getting faster by a steady 3 s/mi (2 s/km) a month, until it reaches what sub-3 needs. Nothing here changes your plan.")
        ui.text(c, if (l == null) "Likely in over 6 years" else if (g.subt.gap <= 0) "Your SubT is there" else "Likely ${GoalMath.my(l)}", 26f, if (l != null && l <= g.dates[0]) GymColors.GOOD else GymColors.WARN, bold = true, top = 4)
        for ((i, d) in g.dates.withIndex()) {
            val t = g.signals.map { s -> val st = s.state(g.months(i)); s.name.removeSuffix(" pace").replace("Critical Power", "CP") to st }
            val sb = SpannableStringBuilder("For ${d.format(FULL)}: ")
            t.forEachIndexed { k, (n, st) -> if (k > 0) sb.append(" · "); val from = sb.length; sb.append("$n ${st.word}"); sb.setSpan(ForegroundColorSpan(tone(st)), from, sb.length, 0) }
            ui.text(c, sb, 14f, GymColors.DIM, top = if (i == 0) 8 else 5)
        }
        for ((i, d) in g.dates.withIndex()) ui.text(c, "${if (i == 0) "First" else "Second"} goal date: ${d.format(FULL)} · change ›", 13.5f, GymColors.LINK, top = if (i == 0) 10 else 6).setOnClickListener {
            DatePickerDialog(ui.a, { _, y, m, dd -> val x = LocalDate.of(y, m + 1, dd).toString(); if (i == 0) Prefs.setMarathonDate(ui.a, x) else Prefs.setMarathonDate2(ui.a, x); again() }, d.year, d.monthValue - 1, d.dayOfMonth)
                .apply { datePicker.minDate = System.currentTimeMillis() + 30L * 86400000 }.show()
        }
    }

    private fun f1(v: Double) = String.format(Locale.US, "%.1f", v)
    /** What a signal's numbers look like: value, and change a month. */
    private fun value(s: GoalMath.Signal, v: Double) = when (s.name) { "SubT pace" -> Fmt.pace(v); "5K" -> SubtModel.time(v); else -> "${v.roundToInt()} W" }
    private fun rate(s: GoalMath.Signal, v: Double) = when (s.name) { "SubT pace" -> "${f1(abs(v) * 60 * Fmt.KM_PER_MI)} s/mi"; "5K" -> "${abs(v).roundToInt()} s"; else -> "${f1(abs(v))} W" }

    private fun rates(ui: GymUi, col: LinearLayout, g: GoalData.Goal) {
        val c = ui.card(col)
        ui.label(c, "Your rate against the rate you need", "Your rate is a straight line through the last 6 months: monthly SubT pace, the CP set in intervals.icu on each run, and your 5K tests and races. CP counts as stalled after 8 weeks without a new high. The 5K now is your best of the last 12 months, or the fastest of the last 6 when that best is older.")
        ui.text(c, "White mark: needed for ${GoalMath.my(g.dates[0])}. Blue mark: for ${GoalMath.my(g.dates[1])}.", 13f, GymColors.DIM, top = 6)
        for (s in g.signals) {
            Rep.rule(ui, c, 12)
            val st = s.state(g.months(0)); val n0 = s.needed(g.months(0)); val n1 = s.needed(g.months(1))
            val r = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(10), 0, 0) }
            val left = LinearLayout(ui.a).apply { orientation = LinearLayout.VERTICAL }; ui.text(left, s.name, 15f, bold = true); r.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val right = LinearLayout(ui.a).apply { orientation = LinearLayout.VERTICAL }; ui.text(right, st.word, 14f, tone(st), bold = true); r.addView(right); c.addView(r)
            ui.text(c, "${value(s, s.now)} now → ${if (s.name == "Critical Power") "~" else ""}${value(s, s.need)} needed", 13f, GymColors.DIM, top = 2)
            if (s.gap <= 0) continue
            val own = if (s.stalledSince != null) 0.0 else s.rate
            ui.addView(c, RateBar(ui.a, own ?: 0.0, n0, n1, tone(st)), ui.dp(20), 6)
            val you = when { s.stalledSince != null -> "no new high since ${GoalMath.my(s.stalledSince)}"; own == null -> "needs two results 4 weeks apart"
                s.name == "Critical Power" -> (if (own >= 0) "+" else "−") + rate(s, own) + " a month"; else -> rate(s, own) + (if (own >= 0) " faster a month" else " slower a month") }
            ui.text(c, "You: $you", 13.5f, GymColors.TEXT, top = 4)
            ui.text(c, "Needed: ${rate(s, n0)} a month for ${GoalMath.my(g.dates[0])}, ${rate(s, n1)} for ${GoalMath.my(g.dates[1])}", 13f, GymColors.DIM, top = 2)
            s.arrives()?.let { ui.text(c, "At your rate: ${GoalMath.my(GoalMath.after(g.today, it))}", 13f, GymColors.DIM, top = 2) }
        }
    }

    private fun cp(ui: GymUi, col: LinearLayout, g: GoalData.Goal) {
        val s = g.cp ?: return; val c = ui.card(col)
        ui.label(c, "CP towards sub-3", "Solid: the CP set in intervals.icu on each run. Dashed: from now at your 6-month rate, and at half of it. What sub-3 needs comes from your running effectiveness, your weight and the share of CP set on the Power tab's Race model.")
        if (g.cpLine.size < 2) { ui.text(c, "Needs a few runs with power.", 14f, GymColors.DIM, top = 6); return }
        ui.addView(c, GoalCpView(ui.a, g), ui.dp(210), 8)
        val k = g.cpSlope
        if (s.gap <= 0) ui.text(c, "Your CP is there.", 14f, GymColors.GOOD, top = 6)
        else if (k == null || k <= 0.1) ui.text(c, "CP hasn't risen over the last 6 months, so there is no date yet.", 13.5f, GymColors.DIM, top = 6)
        else {
            fun on(rate: Double) = (s.gap / rate).let { if (it > 120) "over 10 years" else GoalMath.my(GoalMath.after(g.today, it)) }
            ui.text(c, "At +${f1(k)} W a month (your last 6 months): ${on(k)}. At half that: ${on(k / 2)}." + (s.stalledSince?.let { " It hasn't moved since ${GoalMath.my(it)}." } ?: ""), 13.5f, GymColors.DIM, top = 6)
        }
    }

    private fun work(ui: GymUi, col: LinearLayout, g: GoalData.Goal, again: () -> Unit): GoalData.Work {
        val w = GoalData.work(ui.a, g.today); val c = ui.card(col)
        ui.label(c, "The work · weekly average", "Done: the last 4 full weeks. SubT time is counted by each run's own target. Planned: the next full weeks in your intervals.icu plan, up to 4; distance is estimated where the plan has none.")
        fun bar(name: String, done: String, of: String?, share: Double?) {
            ui.text(c, name, 14f, top = 10); ui.text(c, done + (of?.let { " of $it" } ?: ""), 16f, bold = true, top = 1)
            if (share != null) ui.addView(c, ShareBar(ui.a, share, if (share >= 0.95) GymColors.GOOD else GymColors.WARN), ui.dp(8), 5)
        }
        bar("SubT time, last 4 full weeks", "${w.subt.roundToInt()} min", w.subtPlan?.takeIf { it > 0 }?.let { "${it.roundToInt()} min planned" }, w.subtPlan?.takeIf { it > 0 }?.let { w.subt / it })
        val own = Prefs.goalWeekMi(ui.a)?.let { it * Fmt.M_PER_MI }; val target = own ?: w.metresPlan
        bar("Running, last 4 full weeks", Fmt.dist(w.metres), target?.let { (if (own == null) "~" else "") + ExpDist.whole(it) + if (own == null) " planned" else ", your target" }, target?.let { w.metres / it })
        ui.text(c, if (own == null) "Set my own weekly target ›" else "Change my weekly target ›", 13.5f, GymColors.LINK, top = 8).setOnClickListener {
            val e = EditText(ui.a).apply { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL; setText(Prefs.goalWeekMi(ui.a)?.let { f1(it) } ?: ""); setTextColor(GymColors.TEXT) }
            AlertDialog.Builder(ui.a).setTitle("Weekly running target (miles)").setView(e).setPositiveButton("Save") { _, _ -> e.text.toString().replace(',', '.').toDoubleOrNull()?.takeIf { it in 1.0..200.0 }?.let { Prefs.setGoalWeekMi(ui.a, it); again() } }
                .setNeutralButton("Use the plan") { _, _ -> Prefs.setGoalWeekMi(ui.a, null); again() }.setNegativeButton("Cancel", null).show()
        }
        return w
    }

    private fun races(ui: GymUi, col: LinearLayout, g: GoalData.Goal, raceTimes: (LinearLayout) -> Unit) {
        val b = SubtModel.BASIS ?: return; val c = ui.card(col); val pbs = Prefs.effectivePbs(ui.a); val v = Vdot.of(5000.0, b.seconds); val need = g.subt.need; val nv = SubtModel.vdot(need)
        ui.label(c, "Same fitness, other races", "Sub-3 level: the 5K and half worth the same as a 2:59:59 marathon in Jack Daniels' VDOT formula. ~ is worked out from your 5K, not run.")
        val w = listOf(1.1f, 1f, 1.1f, 1f)
        Rep.cols(ui, c, listOf("RACE" to GymColors.FAINT, "YOUR BEST" to GymColors.FAINT, "SUB-3 LEVEL" to GymColors.FAINT, "TO FIND" to GymColors.FAINT), w, head = true)
        fun row(n: String, now: Double?, est: Boolean, lvl: Double) = Rep.cols(ui, c, listOf(n to GymColors.TEXT, (now?.let { (if (est) "~" else "") + SubtModel.time(it) } ?: "–") to GymColors.TEXT, SubtModel.time(lvl) to GymColors.TEXT,
            (now?.let { if (it <= lvl) "✓" else (if (est) "~" else "") + SubtModel.time(it - lvl) } ?: "–") to if (now != null && now <= lvl) GymColors.GOOD else GymColors.TEXT), w)
        row("5K", b.seconds, false, Vdot.time(nv, 5000.0))
        row("Half", pbs.half?.seconds ?: Vdot.time(v, 21097.5), pbs.half == null, SubtModel.half(need))
        row("Marathon", Vdot.time(v, 42195.0), true, SubtModel.SUB3)
        Rep.cols(ui, c, listOf("VDOT" to GymColors.TEXT, f1(v) to GymColors.TEXT, f1(nv) to GymColors.TEXT, (if (v >= nv) "✓" else f1(nv - v)) to GymColors.TEXT), w)
        raceTimes(c)
    }

    private fun closer(ui: GymUi, col: LinearLayout, g: GoalData.Goal, w: GoalData.Work) {
        val l = ArrayList<Pair<String, String>>()
        if (g.cp != null && g.cp.gap > 0 && g.goalKg != null && g.cpAtGoal != null) l += "Weight" to "at ${f1(g.goalKg)} kg sub-3 needs about ${g.cpAtGoal.roundToInt()} W, not ${g.cp.need.roundToInt()}, if CP holds."
        if (w.subtPlan != null && w.subt < w.subtPlan * 0.95) l += "SubT time" to "the plan has ${w.subtPlan.roundToInt()} min a week. Your last 4 weeks averaged ${w.subt.roundToInt()}."
        if (g.cp?.stalledSince != null && g.cp.gap > 0) l += "CP" to "set by your last tests, with no new high since ${GoalMath.my(g.cp.stalledSince)}. The next CP test shows whether it has moved."
        if (l.isEmpty()) return
        val c = ui.card(col); ui.label(c, "What could bring it closer")
        for ((h, t) in l) { val s = SpannableStringBuilder("$h: $t"); s.setSpan(ForegroundColorSpan(GymColors.TEXT), 0, h.length + 1, 0); s.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, h.length + 1, 0); ui.text(c, s, 14f, GymColors.DIM, top = 7) }
    }

    // ---------------------------------------------------------------- the card on a SubT run's page

    fun workoutCard(a: Activity, col: LinearLayout, id: String) {
        val r = GoalData.run(a, id) ?: return; val s = r.session; val ui = GymUi(a)
        if (r.live.isEmpty() && s.before == null) return
        val c = ui.card(col)
        ui.label(c, "Towards sub-3", "The line runs straight from your SubT pace when it was drawn to the pace sub-3 needs on your goal date, set for this rep length. CP is the one set that day. The 4 weeks before: your other reps of the same length.")
        for ((i, l) in r.live.withIndex()) { val x = s.ahead(l); ui.text(c, GoalMath.aheadText(x, l.to), if (i == 0) 18f else 15f, if (GoalMath.isAhead(x)) GymColors.GOOD else GymColors.WARN, bold = true, top = if (i == 0) 4 else 3) }
        ui.text(c, "${s.minutes}' reps" + (r.live.firstOrNull()?.let { l -> ", where the line is at ${Fmt.paceMi(l.at(s.date) + s.offset)}" + (r.live.getOrNull(1)?.let { " and ${Fmt.paceMi(it.at(s.date) + s.offset)}" } ?: "") } ?: ""), 13f, GymColors.DIM, top = 4)
        val w = listOf(1.5f, 1f, 1.1f); val b = s.before; val T = GymColors.TEXT
        Rep.cols(ui, c, listOf("" to T, "THIS RUN" to GymColors.FAINT, "4 WKS BEFORE" to GymColors.FAINT), w, head = true)
        fun pct(v: Double?) = v?.let { "${(it * 100).roundToInt()}%" } ?: "–"
        fun hr(v: Double?) = v?.let { "${it.roundToInt()} bpm" } ?: "–"
        Rep.cols(ui, c, listOf("Pace" to T, Fmt.paceMi(s.run.pace) to T, (b?.let { Fmt.paceMi(it.pace) } ?: "–") to T), w)
        Rep.cols(ui, c, listOf("Power, % of that day's CP" to T, pct(s.run.share) to T, pct(b?.share) to T), w)
        Rep.cols(ui, c, listOf("Heart rate" to T, hr(s.run.hr) to T, hr(b?.hr) to T), w)
        if (r.week != null) Rep.cols(ui, c, listOf("SubT that week" to T, "${r.week} min" to T, (r.weekPlan?.let { "of $it planned" } ?: "") to GymColors.DIM), w)
        GoalMath.verdict(s)?.let { ui.text(c, it, 13.5f, GymColors.DIM, top = 8) }
        ui.text(c, "See goal ›", 13.5f, GymColors.LINK, top = 8).setOnClickListener { a.startActivity(Notifier.target(a, GoalNotify.TAB)) }
    }
}

/** Your rate as a bar, with the two needed rates marked on it. The first needed rate sits at 70% of the width. */
internal class RateBar(ctx: Context, private val own: Double, private val n0: Double, private val n1: Double, private val color: Int) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val r = 5 * d; val top = height / 2f - r; val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val full = max(n0, n1) / 0.7
        p.color = 0xFF333A49.toInt(); c.drawRoundRect(0f, top, w, top + 2 * r, r, r, p)
        val x = if (full <= 0) w else (own / full).coerceIn(0.015, 1.0).toFloat() * w
        p.color = color; c.drawRoundRect(0f, top, max(x, 2 * r * 0.6f), top + 2 * r, r, r, p)
        fun mark(v: Double, col: Int) { val m = (v / full).toFloat() * w; p.color = 0xFF222733.toInt(); c.drawRect(m - 2.5f * d, 0f, m + 2.5f * d, height.toFloat(), p); p.color = col; c.drawRect(m - 1.2f * d, 0f, m + 1.2f * d, height.toFloat(), p) }
        if (full > 0) { mark(n1, GymColors.LINK); mark(n0, GymColors.TEXT) }
    }
}

internal class ShareBar(ctx: Context, private val share: Double, private val color: Int) : View(ctx) {
    override fun onDraw(c: Canvas) {
        val r = height / 2f; val p = Paint(Paint.ANTI_ALIAS_FLAG); p.color = 0xFF333A49.toInt(); c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, p)
        p.color = color; c.drawRoundRect(0f, 0f, max(height.toFloat(), share.coerceIn(0.0, 1.0).toFloat() * width), height.toFloat(), r, r, p)
    }
}

/** CP so far and where it goes at your 6-month rate and at half of it, with what sub-3 needs at your weight now and at your goal weight. */
internal class GoalCpView(ctx: Context, private val g: GoalData.Goal) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private val s = g.cp!!; private val k = g.cpSlope?.takeIf { it > 0.1 && s.gap > 0 }
    private val from: LocalDate = g.cpLine.first().first
    private val ends = k?.let { listOf(s.gap / it, s.gap / it * 2) }?.map { it.coerceAtMost(48.0) }
    private val to: LocalDate = GoalMath.after(g.today, (ends?.last() ?: 6.0) + 1)
    private val marks = listOfNotNull(s.need, g.cpAtGoal)
    private val lo = (g.cpLine.map { it.second } + marks + s.now).min() - 8
    private val hi = (g.cpLine.map { it.second } + marks + s.now).max() + 12
    private val l = 34 * d
    private fun x(t: LocalDate) = l + (GoalMath.months(from, t) / GoalMath.months(from, to)).toFloat() * (width - l - 6 * d)
    private fun y(v: Double) = 6 * d + ((hi - v) / (hi - lo)).toFloat() * (height - 26 * d)
    private val blue = GymColors.LINK; private val my = DateTimeFormatter.ofPattern("MMM yy", Locale.ENGLISH); private val dm = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
    init {
        contentDescription = "CP towards sub-3"
        Scrubber.attach(this) { px, _ ->
            val t = from.plusDays((GoalMath.months(from, to) * 30.44 * ((px - l) / (width - l - 6 * d)).coerceIn(0f, 1f)).toLong())
            if (t <= g.today) { val q = g.cpLine.lastOrNull { it.first <= t } ?: g.cpLine.first(); Scrubber.Info(x(t), listOf(Scrubber.Dot(y(q.second), blue)), listOf(Scrubber.Line(t.format(dm)), Scrubber.Line("CP ${q.second.roundToInt()} W", blue))) }
            else if (k == null) null
            else { val m = GoalMath.months(g.today, t); val a = minOf(s.now + k * m, s.need); val b = minOf(s.now + k / 2 * m, s.need)
                Scrubber.Info(x(t), listOf(Scrubber.Dot(y(a), blue), Scrubber.Dot(y(b), blue)), listOf(Scrubber.Line(GoalMath.my(t) + " · if it goes on"), Scrubber.Line("Your rate ${a.roundToInt()} W", blue), Scrubber.Line("Half of it ${b.roundToInt()} W", GymColors.DIM))) }
        }
    }
    override fun onDraw(c: Canvas) {
        val grid = Paint().apply { color = 0xFF313644.toInt(); strokeWidth = 1f }; val t = Rep.paint(GymColors.FAINT, 10.5f, d)
        val step = if (hi - lo > 120) 50 else if (hi - lo > 50) 25 else 10
        var v = (Math.ceil(lo / step) * step).toInt(); while (v <= hi) { c.drawLine(l, y(v.toDouble()), width.toFloat(), y(v.toDouble()), grid); c.drawText("$v", 0f, y(v.toDouble()) + 4 * d, t); v += step }
        val dash = DashPathEffect(floatArrayOf(5 * d, 4 * d), 0f); val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        fun need(w: Double, col: Int, label: String, under: Boolean) { pen.color = col; pen.strokeWidth = 1.2f * d; pen.pathEffect = dash; c.drawLine(l, y(w), width.toFloat(), y(w), pen); c.drawText(label, l + 2 * d, y(w) + if (under) 13 * d else -5 * d, Rep.paint(col, 11f, d)) }
        val kg = g.kg?.let { String.format(Locale.US, "%.0f", it) }
        need(s.need, GymColors.WARN, "Sub-3 at $kg kg: ~${s.need.roundToInt()} W", false)
        g.cpAtGoal?.let { need(it, GymColors.GOOD, "at ${String.format(Locale.US, "%.0f", g.goalKg)} kg: ~${it.roundToInt()} W", abs(y(it) - y(s.need)) < 20 * d) }
        if (k != null && ends != null) {
            val p0 = x(g.today) to y(s.now); val e = ends.mapIndexed { i, m -> x(GoalMath.after(g.today, m)) to y(s.now + k / (i + 1) * m) }
            c.drawPath(Path().apply { moveTo(p0.first, p0.second); e.forEach { lineTo(it.first, it.second) }; close() }, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = (blue and 0xFFFFFF) or 0x2E000000 })
            pen.color = blue; pen.strokeWidth = 2 * d; pen.pathEffect = dash; e.forEach { c.drawLine(p0.first, p0.second, it.first, it.second, pen) }
        }
        val path = Path(); g.cpLine.forEachIndexed { i, q -> if (i == 0) path.moveTo(x(q.first), y(q.second)) else { path.lineTo(x(q.first), y(g.cpLine[i - 1].second)); path.lineTo(x(q.first), y(q.second)) } }
        path.lineTo(x(g.today), y(g.cpLine.last().second)); path.lineTo(x(g.today), y(s.now))
        pen.color = blue; pen.strokeWidth = 2.5f * d; pen.pathEffect = null; c.drawPath(path, pen); c.drawCircle(x(g.today), y(s.now), 4.5f * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = blue })
        val n = 5; val span = GoalMath.months(from, to); t.textAlign = Paint.Align.CENTER
        for (i in 0 until n) { val day = GoalMath.after(from, span * i / (n - 1)); val s0 = day.format(my); val hw = t.measureText(s0) / 2; c.drawText(s0, x(day).coerceIn(l / 2 + hw, width - hw), height - 4 * d, t) }
    }
}
