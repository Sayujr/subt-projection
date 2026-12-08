package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt
import dev.subt.trainingwidget.MileageBuild.DayPlan
import dev.subt.trainingwidget.MileageBuild.Seg
import dev.subt.trainingwidget.MileageBuild.Step

/**
 * The Week tab's Build page: setup, suggested ramp, weekly miles chart with the step list, tuning a step day by day, the push to
 * intervals.icu (explicit tap + confirm; it only adds) and the review that follows. The maths is in [MileageBuild]; this draws it.
 * [changed] is called after anything on intervals.icu changed (so the app reloads its calendar).
 */
class BuildUi(private val a: Activity, private val redraw: () -> Unit, private val changed: () -> Unit) {
    private val d = a.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).roundToInt()

    private val TEXT = 0xFFF2F4F8.toInt()
    private val DIM = 0xFF9AA3B2.toInt()
    private val FAINT = 0xFF6B7386.toInt()
    private val GOOD = 0xFF3DD68C.toInt()
    private val WARN = 0xFFFFC53D.toInt()
    private val BAD = 0xFFFF7A7A.toInt()
    private val BLUE = 0xFF4EA1FF.toInt()
    private val ORANGE = 0xFFFF9F5A.toInt()
    private val TILE = 0xFF222733.toInt()
    private val PAST = 0xFF8A94A6.toInt()
    private val LIGHT = 0xFF4A5468.toInt()
    private fun segColor(s: Seg) = when (s) { Seg.EASY -> GOOD; Seg.SUBT -> ORANGE; else -> BLUE }

    /** What the page needs from intervals.icu, read once per visit (pull by leaving the page and coming back). */
    private class Data(
        val week: MileageBuild.BaseWeek?, val originals: List<MileageBuild.Session>, val est: MileageBuild.Estimates,
        val weeks: List<Pair<LocalDate, Double>>,
    )

    private var data: Data? = null
    private var loading = false
    private var error: String? = null
    private var selStep = -1
    private var selDow = -1
    private val userPlan = HashMap<Int, List<DayPlan>>()
    private var pushing = false
    private var busy: String? = null
    private var reviewOpen = true
    private var ticked = HashSet<Long>()
    private var tickedAt = -1L

    companion object {
        /** Work laps by activity id, kept while the app runs (a finished session's laps don't change). */
        private val lapCache = java.util.concurrent.ConcurrentHashMap<String, List<MileageBuild.Lap>>()
    }

    // ---------------------------------------------------------------- small views

    private fun tv(parent: ViewGroup, t: CharSequence, sp: Float = 13f, color: Int = TEXT, bold: Boolean = false, top: Int = 0): TextView {
        val v = TextView(a).apply {
            text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color)
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(top), 0, 0)
        }
        parent.addView(v); return v
    }

    private fun label(parent: ViewGroup, t: String, color: Int = DIM, top: Int = 0) =
        tv(parent, t.uppercase(Locale.getDefault()), 11f, color, top = top).apply { letterSpacing = 0.08f }

    private fun card(parent: LinearLayout): LinearLayout {
        val c = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundResource(R.drawable.tile_bg); setPadding(dp(14), dp(12), dp(14), dp(14)) }
        parent.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        return c
    }

    private fun pill(text: String, color: Int = TEXT, onClick: (() -> Unit)?): TextView = TextView(a).apply {
        this.text = text; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(color)
        setBackgroundResource(R.drawable.chip_off); setPadding(dp(11), dp(5), dp(11), dp(5)); gravity = Gravity.CENTER
        if (onClick != null) setOnClickListener { onClick() }
    }

    /** "Label ........ [pill]" row. */
    private fun row(parent: LinearLayout, k: String, right: View, divider: Boolean = true) {
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, dp(6)) }
        r.addView(TextView(a).apply { text = k; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(DIM) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(right)
        parent.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (divider) parent.addView(View(a).apply { setBackgroundColor(0xFF2A3040.toInt()) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
    }

    private fun button(parent: LinearLayout, text: String, primary: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
        parent.addView(TextView(a).apply {
            this.text = text; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(if (!enabled) FAINT else if (primary) 0xFF0B0D12.toInt() else TEXT)
            if (primary && enabled) setBackgroundColor(BLUE) else setBackgroundResource(R.drawable.chip_off)
            setPadding(dp(12), dp(11), dp(12), dp(11))
            if (enabled) setOnClickListener { onClick() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
    }

    private fun choose(title: String, options: List<String>, current: Int, onPick: (Int) -> Unit) {
        AlertDialog.Builder(a).setTitle(title).setSingleChoiceItems(options.toTypedArray(), current) { dlg, i -> dlg.dismiss(); onPick(i) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun askNumber(title: String, hint: String, initial: String, decimal: Boolean, onOk: (Double) -> Unit) {
        val et = EditText(a).apply {
            setText(initial); setSelection(initial.length); this.hint = hint
            inputType = InputType.TYPE_CLASS_NUMBER or (if (decimal) InputType.TYPE_NUMBER_FLAG_DECIMAL else 0)
        }
        AlertDialog.Builder(a).setTitle(title).setView(et)
            .setPositiveButton("OK") { _, _ -> et.text.toString().replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 }?.let(onOk) }
            .setNegativeButton("Cancel", null).show()
    }

    // ---------------------------------------------------------------- loading

    private fun load(creds: Credentials) {
        loading = true; error = null
        Thread {
            val r = runCatching {
                val api = IcuApi(creds)
                val today = LocalDate.now()
                val thisMonday = MileageBuild.mondayOf(today)
                val events = api.fetchBuildEvents(thisMonday, thisMonday.plusWeeks(40).plusDays(6))
                val sessions = events.mapNotNull { MileageBuild.parseSession(it) }
                val races = events.filter { it.optString("category").startsWith("RACE") }
                    .mapNotNull { runCatching { LocalDate.parse(it.optString("start_date_local").take(10)) }.getOrNull() }
                val oldest = MileageBuild.mondayOf(minOf(LocalDate.of(today.year, 1, 1), today.minusDays(183)))
                val hist = api.fetchBuildHistory(oldest, today)
                val half = today.minusDays(183).toString()
                val subt = hist.filter { it.date >= half && SubtWorkouts.isSubtWorkout(it.name) && !lapCache.containsKey(it.id) }.sortedByDescending { it.date }.take(30)
                val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
                try {
                    subt.map { h -> pool.submit<Unit> { runCatching { lapCache.put(h.id, api.fetchWorkLaps(h.id)) }; Unit } }.forEach { runCatching { it.get() } }
                } finally { pool.shutdown() }
                val withLaps = hist.map { h -> lapCache[h.id]?.let { h.copy(laps = it) } ?: h }
                val est = MileageBuild.estimate(withLaps.filter { it.date >= half })
                val weeks = MileageBuild.weeklyMiles(hist, oldest, thisMonday.minusWeeks(1))
                Data(MileageBuild.pickBaseWeek(sessions, races, today), sessions, est, weeks)
            }
            a.runOnUiThread {
                loading = false
                r.onSuccess { data = it }.onFailure { error = it.message ?: it.javaClass.simpleName }
                redraw()
            }
        }.start()
    }

    /** Leaving and re-entering the page reads intervals.icu again. */
    fun reset() { data = null; error = null; selStep = -1; selDow = -1; userPlan.clear() }

    // ---------------------------------------------------------------- page

    fun draw(col: LinearLayout, wDp: Int) {
        val rec = Prefs.buildPush(a)?.takeIf { it.reviewing }
        if (rec != null) {
            review(col, rec)
            if (reviewOpen) return
        }
        val creds = Prefs.credentials(a)
        if (creds == null) { tv(col, "Connect intervals.icu in ⚙ settings", 13f, DIM, top = 8); return }
        val dt = data
        if (dt == null) {
            if (!loading && error == null) load(creds)
            if (error != null) {
                tv(col, "Couldn't load: $error", 13f, BAD, top = 8)
                button(col, "Try again", false) { error = null; redraw() }
            } else tv(col, "Loading your plan and history…", 13f, DIM, top = 8)
            return
        }
        val week = dt.week
        if (week == null) { tv(col, "No planned runs in the next four weeks on intervals.icu: nothing to build on.", 13f, DIM, top = 8); return }
        val snap = Prefs.snapshot(a)
        val today = LocalDate.now()
        val est = dt.est
        val bm = MileageBuild.baseMetrics(week, est)
        val base = bm.miles
        val setup = Prefs.buildSetup(a)
        val st = MileageBuild.steps(base, setup, week.monday)
        val advice = MileageBuild.advise(snap, today, week, base, setup, dt.weeks)
        setupCard(col, setup, base, week)
        adviceCard(col, advice)
        chartCard(col, dt, setup, st, base, bm, est, wDp)
        val k = selStep
        if (k in 1 until st.size && rec == null) tuneCard(col, dt, week, setup, st, k, base, bm, est, snap, today, wDp)
        else if (k in 1 until st.size) tv(col, "A push is waiting for review above; tuning opens again once you have decided.", 12f, DIM, top = 4)
        tv(col, "Estimates come from your own runs of the last six months: easy ${est.counts["easy"]}, E-Steady ${est.counts["steady"]}, long ${est.counts["long"]}, SubT ${est.counts["subt"]}.", 11f, FAINT, top = 2)
    }

    // ---------------------------------------------------------------- setup

    private fun saveSetup(s: MileageBuild.Setup) { Prefs.saveBuildSetup(a, s); userPlan.clear(); selStep = -1; selDow = -1; redraw() }

    private fun capText(min: Int) = MileageBuild.timeText(min)

    private fun setupCard(col: LinearLayout, s: MileageBuild.Setup, base: Double, week: MileageBuild.BaseWeek) {
        val c = card(col)
        label(c, "Mileage build")
        // Grow by [Miles | %]
        val seg = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        fun segChip(t: String, on: Boolean, f: () -> Unit) = seg.addView(TextView(a).apply {
            text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); gravity = Gravity.CENTER
            setTextColor(if (on) TEXT else DIM); setBackgroundResource(if (on) R.drawable.chip_on else R.drawable.chip_off)
            setPadding(dp(14), dp(5), dp(14), dp(5)); setOnClickListener { f() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(4) })
        segChip("Miles", s.growBy == MileageBuild.GrowBy.MILES) { saveSetup(s.copy(growBy = MileageBuild.GrowBy.MILES, targetMiles = MileageBuild.targetOf(base, s).coerceAtLeast(base + 1))) }
        segChip("%", s.growBy == MileageBuild.GrowBy.PCT) { saveSetup(s.copy(growBy = MileageBuild.GrowBy.PCT)) }
        row(c, "Grow by", seg)
        tv(c, "Your week now: ${MileageBuild.miKm(base)} · ${MileageBuild.timeText(week.minutes)} (the plan as written for the week of ${MileageBuild.dateText(week.monday)})", 12f, DIM, top = 4)
        if (s.growBy == MileageBuild.GrowBy.MILES) {
            row(c, "Target", pill("${MileageBuild.miKm(s.targetMiles)} ▾") {
                askNumber("Target miles a week", "miles", MileageBuild.mi(s.targetMiles), true) { saveSetup(s.copy(targetMiles = it)) }
            })
            row(c, "Each step", pill("+${MileageBuild.mi(s.stepMiles)} mi ▾") {
                val opts = listOf(1.0, 1.5, 2.0, 2.5, 3.0, 4.0, 5.0)
                choose("Each step (miles)", opts.map { "+${MileageBuild.mi(it)} mi (${MileageBuild.km(it)} km)" }, opts.indexOfFirst { it == s.stepMiles }) { saveSetup(s.copy(stepMiles = opts[it])) }
            })
        } else {
            tv(c, "Total increase on your week now", 12f, DIM, top = 6)
            val qs = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
            val picks = listOf(10.0, 20.0, 30.0, 40.0)
            fun quick(title: String, line2: String, line3: String, on: Boolean, f: () -> Unit) = qs.addView(TextView(a).apply {
                text = "$title\n$line2\n$line3"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); gravity = Gravity.CENTER
                setTextColor(if (on) TEXT else DIM); setBackgroundResource(if (on) R.drawable.chip_on else R.drawable.chip_off)
                setPadding(dp(2), dp(6), dp(2), dp(6)); setOnClickListener { f() }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) })
            for (p in picks) {
                val m = base * (1 + p / 100.0)
                quick("+${p.toInt()}%", "${MileageBuild.mi(m)} mi", "${MileageBuild.km(m)} km", s.targetPct == p) { saveSetup(s.copy(targetPct = p)) }
            }
            val custom = s.targetPct !in picks
            val cm = base * (1 + s.targetPct / 100.0)
            quick("Custom", if (custom) MileageBuild.pctText(s.targetPct) else "__ %", if (custom) "${MileageBuild.mi(cm)} mi · ${MileageBuild.km(cm)} km" else "", custom) {
                askNumber("Custom increase (%)", "percent", MileageBuild.mi(s.targetPct), true) { saveSetup(s.copy(targetPct = it.coerceAtMost(200.0))) }
            }
            c.addView(qs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4); bottomMargin = dp(4) })
            row(c, "Each step", pill("${MileageBuild.pctText(s.stepPct)} ▾") {
                val opts = listOf(2.5, 3.0, 5.0, 7.5, 10.0)
                choose("Each step (% of your week now)", opts.map { MileageBuild.pctText(it) + " · ${MileageBuild.miKm(base * it / 100.0)}" }, opts.indexOfFirst { it == s.stepPct }) { saveSetup(s.copy(stepPct = opts[it])) }
            })
        }
        row(c, "Hold each step", pill("${s.holdWeeks} weeks ▾") {
            val opts = (2..8).toList()
            choose("Hold each step", opts.map { "$it weeks" }, opts.indexOf(s.holdWeeks)) { saveSetup(s.copy(holdWeeks = opts[it])) }
        })
        row(c, "A lighter week between steps", pill(if (s.lighter) "On ▾" else "Off ▾") {
            choose("A lighter week between steps (the previous step's level)", listOf("On", "Off"), if (s.lighter) 0 else 1) { saveSetup(s.copy(lighter = it == 0)) }
        })
        row(c, "Long run cap", pill("${capText(s.capMin)} ▾") {
            val opts = (90..210 step 10).toList()
            choose("Long run cap", opts.map { capText(it) }, opts.indexOf(s.capMin)) { saveSetup(s.copy(capMin = opts[it])) }
        })
        row(c, "Runs", pill("One a day") { Toast.makeText(a, "Added time goes onto the runs you already have; a second run is never added.", Toast.LENGTH_LONG).show() }, divider = false)
    }

    private fun adviceCard(col: LinearLayout, adv: MileageBuild.Advice) {
        val c = card(col)
        label(c, "Suggested ramp")
        tv(c, adv.summary, 13f, TEXT, bold = true, top = 4)
        adv.fastest?.let { tv(c, it, 12f, DIM, top = 4) }
        adv.biggest?.let { tv(c, it, 12f, DIM, top = 2) }
        for (w in adv.warnings) tv(c, "⚠ $w", 12f, WARN, top = 4)
    }

    // ---------------------------------------------------------------- chart and step list

    private class Bar(val v: Double, val color: Int, val text: String?, val hi: Boolean, val alpha: Int = 255)
    private class HLine(val v: Double, val text: String)

    private inner class WeeksChart(ctx: Context, val bars: List<Bar>, val lines: List<HLine>) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val left = dp(26).toFloat(); val bottom = h - dp(16); val top = dp(10).toFloat()
            val maxV = max(bars.maxOfOrNull { it.v } ?: 10.0, lines.maxOfOrNull { it.v } ?: 0.0).let { max(it * 1.1, 10.0) }
            fun y(v: Double) = (bottom - (v / maxV) * (bottom - top)).toFloat()
            p.textSize = sp(9f); p.color = FAINT; p.strokeWidth = 1f; p.style = Paint.Style.FILL
            val stepV = if (maxV > 80) 40 else 20
            var g = 0
            while (g <= maxV) {
                p.color = 0xFF2A3040.toInt(); c.drawLine(left, y(g.toDouble()), w, y(g.toDouble()), p)
                p.color = FAINT; p.textAlign = Paint.Align.LEFT; c.drawText("$g", 0f, y(g.toDouble()) + sp(3f), p)
                g += stepV
            }
            val bw = (w - left) / max(bars.size, 1)
            bars.forEachIndexed { i, b ->
                p.color = b.color; p.alpha = if (b.hi) 255 else b.alpha
                c.drawRoundRect(RectF(left + i * bw + 1.5f * d, y(b.v), left + (i + 1) * bw - 1.5f * d, bottom), 2f * d, 2f * d, p)
                p.alpha = 255
                if (b.text != null) { p.color = DIM; p.textAlign = Paint.Align.CENTER; p.textSize = sp(9f); c.drawText(b.text, left + i * bw + bw / 2, bottom + sp(11f), p) }
            }
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f * d; p.color = 0xFFC9D1DE.toInt(); p.pathEffect = DashPathEffect(floatArrayOf(4 * d, 3 * d), 0f)
            for (l in lines) c.drawLine(left, y(l.v), w, y(l.v), p)
            p.pathEffect = null; p.style = Paint.Style.FILL; p.color = 0xFFE8ECF2.toInt(); p.textAlign = Paint.Align.RIGHT; p.textSize = sp(9f)
            for (l in lines) c.drawText(l.text, w - 2 * d, y(l.v) - 3 * d, p)
        }
    }

    private fun chartCard(col: LinearLayout, dt: Data, s: MileageBuild.Setup, st: List<Step>, base: Double, bm: MileageBuild.Metrics, est: MileageBuild.Estimates, wDp: Int) {
        val c = card(col)
        label(c, "Weekly miles")
        val ys = MileageBuild.yearStats(dt.weeks, LocalDate.now())
        tv(c, if (ys != null) "Dashed: this year's average and peak week" else "Weekly run miles from your history, then the plan", 12f, DIM, top = 2)
        val bars = ArrayList<Bar>()
        val hist = dt.weeks.takeLast(10)
        hist.forEachIndexed { i, w -> bars += Bar(w.second, PAST, if (i % 4 == 0) MileageBuild.dateText(w.first) else null, false) }
        val levels = MileageBuild.timeline(st, s)
        levels.forEachIndexed { i, l ->
            val hi = selStep >= 0 && l.kind == MileageBuild.WeekKind.STEP && l.step == selStep
            val color = when (l.kind) { MileageBuild.WeekKind.LIGHTER -> LIGHT; else -> GOOD }
            bars += Bar(l.miles, color, if ((hist.size + i) % 4 == 0) MileageBuild.dateText(l.monday) else null, hi || selStep < 0, 130)
        }
        val lines = ys?.let { listOf(HLine(it.first, "avg ${MileageBuild.mi(it.first)}"), HLine(it.second, "peak ${MileageBuild.mi(it.second)}")) } ?: emptyList()
        c.addView(WeeksChart(a, bars, lines), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(170)).apply { topMargin = dp(6) })
        for (step in st) stepRow(c, step, s, base, bm, est, dt)
        if (st.size < 2) tv(c, "Raise the target above your week now to get steps.", 12f, DIM, top = 6)
    }

    /** The planned step (or the user's tuned version). */
    private fun planFor(dt: Data, week: MileageBuild.BaseWeek, s: MileageBuild.Setup, st: List<Step>, k: Int, base: Double): List<DayPlan> =
        userPlan[k] ?: if (k == 0) (0..6).map { DayPlan(it, week.days[it]) } else MileageBuild.autoPlan(week, base, st[k].miles, dt.est, s.capMin)

    private fun stepRow(c: LinearLayout, step: Step, s: MileageBuild.Setup, base: Double, bm: MileageBuild.Metrics, est: MileageBuild.Estimates, dt: Data) {
        val week = dt.week!!
        val plan = planFor(dt, week, s, MileageBuild.steps(base, s, week.monday), step.index, base)
        val pm = MileageBuild.planMetrics(plan, est)
        val on = step.index == selStep
        val r = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(if (on) R.drawable.chip_on else R.drawable.chip_off); setPadding(dp(10), dp(8), dp(10), dp(8))
            if (step.index > 0) setOnClickListener { selStep = if (on) -1 else step.index; selDow = -1; redraw() }
        }
        val left = if (step.index == 0) "Now · from ${MileageBuild.dateText(step.start)}" else "${step.label} · from ${MileageBuild.dateText(step.start)}"
        r.addView(TextView(a).apply { text = left; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(TEXT) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(a).apply {
            text = "${MileageBuild.miKm(pm.miles)} · ${MileageBuild.timeText(pm.minutes)}" + if (step.index > 0) " ›" else ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(TEXT); gravity = Gravity.END
        })
        c.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
    }

    // ---------------------------------------------------------------- tune a step

    private class DBar(val baseMin: Int, val addMin: Int, val color: Int, val rest: Boolean, val sel: Boolean)

    private inner class DayBars(ctx: Context, val bars: List<DBar>, val tap: (Int) -> Unit) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val bottom = h - dp(16); val top = dp(18).toFloat()
            val maxM = max(bars.maxOfOrNull { it.baseMin + it.addMin } ?: 60, 60).toFloat()
            val bw = w / bars.size
            bars.forEachIndexed { i, b ->
                val x0 = i * bw + 6 * d; val x1 = (i + 1) * bw - 6 * d
                fun y(m: Int) = bottom - m / maxM * (bottom - top)
                p.textAlign = Paint.Align.CENTER; p.textSize = sp(10f)
                p.style = Paint.Style.FILL
                if (b.baseMin > 0) { p.color = b.color; c.drawRoundRect(RectF(x0, y(b.baseMin), x1, bottom), 3 * d, 3 * d, p) }
                if (b.addMin > 0) {
                    p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f * d; p.color = b.color; p.pathEffect = DashPathEffect(floatArrayOf(3 * d, 2 * d), 0f)
                    c.drawRoundRect(RectF(x0 + d, y(b.baseMin + b.addMin), x1 - d, y(b.baseMin) - 2 * d), 2 * d, 2 * d, p)
                    p.pathEffect = null; p.style = Paint.Style.FILL; p.color = 0xFF0B0D12.toInt()
                    p.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    c.drawText("+${b.addMin}m", (x0 + x1) / 2, (y(b.baseMin) + y(b.baseMin + b.addMin)) / 2 + sp(4f), p)
                    p.typeface = Typeface.DEFAULT
                }
                if (b.sel) {
                    p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f * d; p.color = BLUE
                    c.drawRoundRect(RectF(x0 - 3 * d, y(b.baseMin + b.addMin) - 16 * d, x1 + 3 * d, bottom + 2 * d), 5 * d, 5 * d, p)
                }
                p.style = Paint.Style.FILL; p.color = TEXT
                c.drawText(if (b.baseMin + b.addMin > 0) MileageBuild.timeText(b.baseMin + b.addMin) else "rest", (x0 + x1) / 2, y(b.baseMin + b.addMin) - 5 * d, p)
                p.color = DIM; c.drawText(MileageBuild.dayName(i).take(1), (x0 + x1) / 2, bottom + sp(12f), p)
            }
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_UP && width > 0) { tap((e.x / width * bars.size).toInt().coerceIn(0, bars.size - 1)); performClick() }
            return true
        }
        override fun performClick(): Boolean = super.performClick()
    }

    private fun tile(parent: LinearLayout, title: String, value: String, sub: String, subColor: Int = DIM): View {
        val t = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(TILE); setPadding(dp(9), dp(7), dp(9), dp(7)) }
        tv(t, title, 11f, DIM)
        tv(t, value, 16f, TEXT, bold = true)
        tv(t, sub, 11f, subColor)
        parent.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        return t
    }

    private fun signedMi(v: Double) = (if (v >= 0) "+" else "−") + MileageBuild.mi(kotlin.math.abs(v))

    private fun tuneCard(
        col: LinearLayout, dt: Data, week: MileageBuild.BaseWeek, s: MileageBuild.Setup, st: List<Step>, k: Int, base: Double,
        bm: MileageBuild.Metrics, est: MileageBuild.Estimates, snap: Snapshot?, today: LocalDate, wDp: Int,
    ) {
        val step = st[k]
        val plan = planFor(dt, week, s, st, k, base)
        val c = card(col)
        label(c, "Step $k · ${MileageBuild.dateText(step.start)} – ${MileageBuild.dateText(MileageBuild.stepEnd(step))}")
        tv(c, "${step.label} on your week now (the plan as written). Tap a day to tune it.", 12f, DIM, top = 2)
        val bars = plan.map { p -> DBar(p.baseMin + p.repDeltaMin, p.addMin, p.base?.let { segColor(it.seg) } ?: FAINT, p.base == null, p.dow == selDow) }
        c.addView(DayBars(a, bars) { i -> selDow = if (selDow == i) -1 else i; redraw() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150)).apply { topMargin = dp(6) })
        tv(c, "● Easy  ● E-Steady / long  ● SubT   ┆ added easy", 11f, DIM, top = 4)
        fun edit(i: Int, f: (DayPlan) -> DayPlan) {
            userPlan[k] = plan.mapIndexed { j, p -> if (j == i) f(p) else p }; redraw()
        }
        val sel = plan.getOrNull(selDow)
        if (sel != null) {
            val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(TILE); setPadding(dp(12), dp(10), dp(12), dp(10)) }
            val b = sel.base
            label(box, "${MileageBuild.dayName(sel.dow)} · ${b?.seg?.label ?: "rest"}")
            if (b == null) tv(box, "A rest day stays a rest day: the app never adds a second run or a new one.", 12f, DIM, top = 4)
            else {
                val ctl = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                ctl.addView(pill("−5m", if (sel.addMin >= 5) TEXT else FAINT) { if (sel.addMin >= 5) edit(sel.dow) { it.copy(addMin = it.addMin - 5) } })
                ctl.addView(TextView(a).apply { text = MileageBuild.timeText(sel.totalMin); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(TEXT); setPadding(dp(10), 0, dp(10), 0)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
                val canAdd = sel.totalMin + 5 <= s.capMin
                ctl.addView(pill("+5m", if (canAdd) TEXT else FAINT) {
                    if (canAdd) edit(sel.dow) { it.copy(addMin = it.addMin + 5) } else Toast.makeText(a, "Capped at ${capText(s.capMin)}", Toast.LENGTH_SHORT).show()
                })
                row(box, "Time", ctl)
                row(box, "Added", TextView(a).apply {
                    text = if (sel.addMin > 0) "+${sel.addMin}m easy at the end" else "none"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(TEXT)
                })
                if (b.seg == Seg.SUBT && b.reps > 0) {
                    val rc = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                    rc.addView(pill("−", TEXT) { if (sel.reps > 1) edit(sel.dow) { it.copy(reps = it.reps - 1) } })
                    rc.addView(TextView(a).apply { text = "${sel.reps}×"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(TEXT); setPadding(dp(10), 0, dp(10), 0) })
                    rc.addView(pill("+", TEXT) { if (sel.totalMin + sel.repMin <= s.capMin) edit(sel.dow) { it.copy(reps = it.reps + 1) } })
                    row(box, "Reps", rc)
                    val lc = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                    lc.addView(pill("−", TEXT) { if (sel.repMin > 1) edit(sel.dow) { it.copy(repMin = it.repMin - 1) } })
                    lc.addView(TextView(a).apply { text = "${sel.repMin}′"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(TEXT); setPadding(dp(10), 0, dp(10), 0) })
                    lc.addView(pill("+", TEXT) { if (sel.totalMin + sel.reps <= s.capMin) edit(sel.dow) { it.copy(repMin = it.repMin + 1) } })
                    row(box, "Rep length (power bands unchanged)", lc)
                }
                val targets = plan.filter { it.base != null && it.dow != sel.dow }.map { it.dow }
                if (sel.addMin > 0 && targets.isNotEmpty()) {
                    row(box, "Move added time to", pill("${MileageBuild.dayName(sel.dow)} ▾") {
                        choose("Move ${sel.addMin}m of added easy time to", targets.map { MileageBuild.dayName(it) }, -1) { ix ->
                            val to = targets[ix]
                            if (plan[to].totalMin + sel.addMin > s.capMin) Toast.makeText(a, "That day would pass the ${capText(s.capMin)} cap", Toast.LENGTH_LONG).show()
                            else { userPlan[k] = plan.map { p -> when (p.dow) { sel.dow -> p.copy(addMin = 0); to -> p.copy(addMin = p.addMin + sel.addMin); else -> p } }; redraw() }
                        }
                    }, divider = false)
                }
            }
            c.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        }
        // Tiles
        val pm = MileageBuild.planMetrics(plan, est)
        val extra = DoubleArray(7) { MileageBuild.extraLoad(plan[it], est) }
        val sim = snap?.let { runCatching { MileageBuild.simulateStep(it, today, week, step.start, extra) }.getOrNull() }
        val r1 = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        tile(r1, "Miles", MileageBuild.miKm(pm.miles), signedMi(pm.miles - bm.miles) + " mi", if (pm.miles >= bm.miles) GOOD else WARN)
        tile(r1, "Time", MileageBuild.timeText(pm.minutes), (if (pm.minutes >= bm.minutes) "+" else "−") + MileageBuild.timeText(kotlin.math.abs(pm.minutes - bm.minutes)), GOOD)
        tile(r1, "Run load", "≈${pm.load.roundToInt()}", (if (pm.load >= bm.load) "+" else "−") + kotlin.math.abs(pm.load - bm.load).roundToInt(), GOOD)
        c.addView(r1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        val r2 = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        tile(r2, "Fitness in 6 wk", sim?.fitnessVsPlan?.let { WhatIf.signed1(it) } ?: "–", "vs plan")
        tile(r2, "Form at wk 6", sim?.zone?.label?.removeSuffix(" zone") ?: "–", sim?.formAvg?.let { FormCalc.fmt(it) + " avg" } ?: "", sim?.zone?.color ?: DIM)
        val over = pm.longMin > s.capMin
        tile(r2, "Long run", if (pm.longMin > 0) MileageBuild.timeText(pm.longMin) else "–", if (pm.longMin == 0) "none planned" else if (over) "over the ${capText(s.capMin)} cap" else if (pm.longMin == s.capMin) "at cap" else "cap ${capText(s.capMin)}", if (over) WARN else DIM)
        c.addView(r2, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        // Push
        val mondays = (0 until step.weeks).map { step.start.plusWeeks(it.toLong()) }
        val events = MileageBuild.buildPush(plan, dt.originals, mondays)
        val withPlan = mondays.count { m -> dt.originals.any { it.date >= m && it.date <= m.plusDays(6) } }
        val canPush = events.isNotEmpty() && !pushing
        button(c, if (pushing) "Adding to intervals…" else if (events.isEmpty()) "Nothing to add for this step" else MileageBuild.pushLabel(step.label, events.size), true, canPush) { confirmPush(step, events) }
        tv(c, "Only adds new sessions. Nothing on intervals is changed or removed. $withPlan of ${mondays.size} weeks of this step have a plan on intervals" +
            if (withPlan < mondays.size) " (nothing is added for the others)." else ".", 11f, DIM, top = 6)
    }

    // ---------------------------------------------------------------- push (explicit tap + confirm; only adds)

    private fun confirmPush(step: Step, events: List<MileageBuild.NewEvent>) {
        val creds = Prefs.credentials(a) ?: return
        val first = events.minOf { it.date }; val last = events.maxOf { it.date }
        AlertDialog.Builder(a).setTitle("Add ${events.size} planned session${if (events.size == 1) "" else "s"} to intervals.icu?")
            .setMessage("${step.label}: new planned runs from $first to $last, each a copy of a session on your plan with easy time added (or the rep change you tuned).\n\n" +
                "Nothing on intervals.icu is changed or removed. The old sessions stay until you remove them in the review that follows; you can undo the push there.")
            .setPositiveButton("Add ${events.size}") { _, _ -> doPush(creds, step, events) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun doPush(creds: Credentials, step: Step, events: List<MileageBuild.NewEvent>) {
        pushing = true; redraw()
        Thread {
            val api = IcuApi(creds)
            val made = ArrayList<MileageBuild.Pushed>()
            var err: String? = null
            for (e in events) {
                try {
                    val id = api.createBuildEvent(e)
                    made += MileageBuild.Pushed(id, e.replaces, e.date, e.origLabel, e.newLabel)
                    // saved after every event, so Undo can always remove exactly what exists
                    Prefs.saveBuildPush(a, MileageBuild.PushRecord(step.label, System.currentTimeMillis(), made.toList(), true))
                } catch (ex: Exception) { err = ex.message ?: ex.javaClass.simpleName; break }
            }
            a.runOnUiThread {
                pushing = false; reviewOpen = true
                Toast.makeText(a, if (err == null) "Added ${made.size} sessions to intervals.icu" else "Stopped after ${made.size} of ${events.size}: $err", Toast.LENGTH_LONG).show()
                changed(); redraw()
            }
        }.start()
    }

    // ---------------------------------------------------------------- review after a push

    private fun review(col: LinearLayout, rec: MileageBuild.PushRecord) {
        if (tickedAt != rec.at) { tickedAt = rec.at; ticked = HashSet(MileageBuild.reviewRows(rec).mapNotNull { it.origId }) }
        val banner = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF2A2414.toInt()); setPadding(dp(12), dp(9), dp(12), dp(9)) }
        val rows = MileageBuild.reviewRows(rec)
        val n = rec.items.size
        tv(banner, "$n new session${if (n == 1) "" else "s"} added · ${rows.size} old one${if (rows.size == 1) "" else "s"} still on intervals.", 13f, WARN, bold = true)
        tv(banner, "Until you remove them, the plan counts both. Charts here count only the new ones.", 12f, TEXT, top = 2)
        col.addView(banner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        if (!reviewOpen) { button(col, "Review the old sessions", false) { reviewOpen = true; redraw() }; return }
        val c = card(col)
        label(c, "Remove the sessions they replace")
        tv(c, "Only these, one per day. Nothing else is touched.", 12f, DIM, top = 2)
        for (r in rows) {
            val id = r.origId ?: continue
            val line = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, dp(6)); gravity = Gravity.CENTER_VERTICAL }
            line.addView(CheckBox(a).apply {
                isChecked = id in ticked; buttonTintList = ColorStateList.valueOf(BLUE)
                setOnCheckedChangeListener { _, on -> if (on) ticked.add(id) else ticked.remove(id); redraw() }
            })
            val t = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            tv(t, r.origLabel, 13f, TEXT, bold = true)
            tv(t, "replaced by ${r.newLabel}", 12f, DIM)
            line.addView(t)
            c.addView(line)
        }
        val removable = MileageBuild.removableOriginals(rec, ticked)
        button(c, "Remove ${removable.size} ticked from intervals", true, removable.isNotEmpty() && busy == null) { confirmRemove(rec, removable) }
        button(c, "Keep both for now", false) { reviewOpen = false; redraw() }
        button(c, "Undo push · deletes only the ${rec.items.size} new one${if (rec.items.size == 1) "" else "s"}", false, busy == null) { confirmUndo(rec) }
        busy?.let { tv(c, it, 12f, DIM, top = 6) }
    }

    private fun confirmRemove(rec: MileageBuild.PushRecord, ids: List<Long>) {
        val creds = Prefs.credentials(a) ?: return
        AlertDialog.Builder(a).setTitle("Delete ${ids.size} planned session${if (ids.size == 1) "" else "s"} from intervals.icu?")
            .setMessage("Only the ticked old sessions are deleted. The new ones stay, and so does everything else on your calendar.")
            .setPositiveButton("Delete ${ids.size}") { _, _ ->
                busy = "Removing…"; redraw()
                Thread {
                    val api = IcuApi(creds)
                    val gone = HashSet<Long>(); var err: String? = null
                    for (id in ids) { try { api.deleteEvent(id); gone += id } catch (ex: Exception) { err = ex.message ?: ex.javaClass.simpleName; break } }
                    if (err == null) Prefs.saveBuildPush(a, null)
                    else Prefs.saveBuildPush(a, rec.copy(items = rec.items.map { if (it.origId in gone) it.copy(origId = null) else it }))
                    a.runOnUiThread {
                        busy = null
                        Toast.makeText(a, if (err == null) "Removed ${gone.size}" else "Removed ${gone.size}, then stopped: $err", Toast.LENGTH_LONG).show()
                        if (err == null) { userPlan.clear(); data = null }
                        changed(); redraw()
                    }
                }.start()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun confirmUndo(rec: MileageBuild.PushRecord) {
        val creds = Prefs.credentials(a) ?: return
        val ids = MileageBuild.undoIds(rec)
        AlertDialog.Builder(a).setTitle("Undo the push?")
            .setMessage("Deletes the ${ids.size} session${if (ids.size == 1) "" else "s"} this app added, and only those. Your original sessions stay as they are.")
            .setPositiveButton("Undo") { _, _ ->
                busy = "Undoing…"; redraw()
                Thread {
                    val api = IcuApi(creds)
                    val gone = HashSet<Long>(); var err: String? = null
                    for (id in ids) { try { api.deleteEvent(id); gone += id } catch (ex: Exception) { err = ex.message ?: ex.javaClass.simpleName; break } }
                    if (err == null) Prefs.saveBuildPush(a, null)
                    else Prefs.saveBuildPush(a, rec.copy(items = rec.items.filter { it.newId !in gone }))
                    a.runOnUiThread {
                        busy = null
                        Toast.makeText(a, if (err == null) "Undone: ${gone.size} removed" else "Removed ${gone.size}, then stopped: $err", Toast.LENGTH_LONG).show()
                        if (err == null) { userPlan.clear(); data = null }
                        changed(); redraw()
                    }
                }.start()
            }.setNegativeButton("Cancel", null).show()
    }
}
