package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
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
import org.json.JSONObject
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
    /** The day plan opens on the first step until you close it yourself. */
    private var selClosed = false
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
                r.onSuccess { data = it }.onFailure { error = ErrText.shown("BuildUi", it) }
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
        // the old sessions were removed in the review: Undo push still puts them back
        Prefs.buildPush(a)?.takeIf { !it.reviewing && it.removed.isNotEmpty() }?.let { undoCard(col, it) }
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
        val saved = Prefs.buildSetup(a)
        // a saved start before the week after the week now (e.g. gone by) reads as the default
        val first = MileageBuild.firstStepMonday(week.monday, saved)
        val setup = saved.copy(runs = MileageBuild.effectiveRuns(week, saved.runs), start = first.takeIf { it != week.monday.plusWeeks(1) })
        val st = MileageBuild.steps(base, setup, week.monday)
        val ramp = snap?.let { sn -> runCatching { MileageBuild.simulateRamp(sn, today, week, base, setup, est) { k -> planFor(dt, week, setup, st, k, base) } }.getOrNull() }
        val advice = MileageBuild.advise(snap, today, week, base, setup, dt.weeks, est, ramp)
        setupCard(col, setup, base, week)
        adviceCard(col, advice)
        if (selStep < 0 && !selClosed && st.size > 1) selStep = 1
        // the selected step's day-by-day plan opens right under its row in the step list
        val inlinePlan: (LinearLayout, Int) -> Unit = { into, k ->
            if (k in 1 until st.size && rec == null) tuneCard(into, dt, week, setup, st, k, base, bm, est, snap, today, wDp, nested = true)
            else if (k in 1 until st.size) tv(into, "A push is waiting for review above; tuning opens again once you have decided.", 12f, DIM, top = 4)
        }
        chartCard(col, dt, setup, st, base, bm, est, wDp, ramp, inlinePlan)
        if (snap != null && ramp != null) fitnessCard(col, dt, week, setup, st, base, est, snap, today, ramp)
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
            row(c, "Each step", pill("+${MileageBuild.miKm(s.stepMiles)} ▾") {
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
                quick("+${p.toInt()}%", "${MileageBuild.mi(m)} mi", "(${MileageBuild.km(m)} km)", s.targetPct == p) { saveSetup(s.copy(targetPct = p)) }
            }
            val custom = s.targetPct !in picks
            val cm = base * (1 + s.targetPct / 100.0)
            quick("Custom", if (custom) MileageBuild.pctText(s.targetPct) else "__ %", if (custom) MileageBuild.miKm(cm) else "", custom) {
                askNumber("Custom increase (%)", "percent", MileageBuild.mi(s.targetPct), true) { saveSetup(s.copy(targetPct = it.coerceAtMost(200.0))) }
            }
            c.addView(qs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4); bottomMargin = dp(4) })
            row(c, "Each step", pill("${MileageBuild.pctText(s.stepPct)} ▾") {
                val opts = listOf(2.5, 3.0, 5.0, 7.5, 10.0)
                choose("Each step (% of your week now)", opts.map { MileageBuild.pctText(it) + " · ${MileageBuild.miKm(base * it / 100.0)}" }, opts.indexOfFirst { it == s.stepPct }) { saveSetup(s.copy(stepPct = opts[it])) }
            })
        }
        val firstMonday = MileageBuild.firstStepMonday(week.monday, s)
        row(c, "Start", pill("${MileageBuild.dateDow(firstMonday)} ▾") {
            val opts = MileageBuild.startOptions(week.monday)
            choose("Step 1 starts (the week as written, Now, lasts until then)",
                opts.mapIndexed { i, m -> if (i == 0) "${MileageBuild.dateDow(m)} · the week after the week now" else MileageBuild.dateDow(m) },
                opts.indexOf(firstMonday)) { saveSetup(s.copy(start = if (it == 0) null else opts[it])) }
        })
        if (s.start != null) tv(c, "Until then you keep running the week as written (${MileageBuild.dateText(week.monday)} onwards).", 11f, DIM, top = 2)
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
        row(c, "Runs", pill("${s.runs.label} ▾") {
            val opts = MileageBuild.runsOptions(week)
            val n = week.days.count { it != null }
            choose("Runs", opts.map { m ->
                when (m) {
                    MileageBuild.RunsMode.SIX -> "${m.label} (an easy run on ${6 - n} rest day${if (6 - n == 1) "" else "s"})"
                    MileageBuild.RunsMode.SEVEN -> "${m.label} (an easy run on ${7 - n} rest day${if (7 - n == 1) "" else "s"})"
                    else -> m.label
                }
            }, opts.indexOf(s.runs)) { saveSetup(s.copy(runs = opts[it])) }
        }, divider = false)
        tv(c, runsNote(s.runs), 11f, DIM, top = 2)
    }

    private fun runsNote(m: MileageBuild.RunsMode): String {
        val first = when (m) {
            MileageBuild.RunsMode.ONE -> "Added time goes onto the runs you already have; no second run."
            MileageBuild.RunsMode.DOUBLE1 -> "One easy day a week gets a second easy run (30m, in the evening)."
            MileageBuild.RunsMode.DOUBLE2 -> "Two easy days a week get a second easy run (30m, in the evening)."
            MileageBuild.RunsMode.SIX -> "An easy run (30m) goes on rest days to reach six run days."
            MileageBuild.RunsMode.SEVEN -> "An easy run (30m) goes on every rest day: seven run days."
        }
        return if (m == MileageBuild.RunsMode.ONE) first
        else "$first Never on the long-run or SubT day, and not the day before the long run if it can be avoided. These runs take part of each step's increase, so the other runs grow less."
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

    /** [what]: the scrub label's first line (the week, and plan or history). */
    private class Bar(val v: Double, val color: Int, val text: String?, val hi: Boolean, val alpha: Int = 255, val what: String = "")
    private class HLine(val v: Double, val text: String)

    private inner class WeeksChart(ctx: Context, val bars: List<Bar>, val lines: List<HLine>) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)
        init { Scrubber.attach(this, hold = true) { x, _ -> scrub(x) } }
        /** Hold and slide: the week under your finger and its miles. */
        private fun scrub(x: Float): Scrubber.Info? {
            if (bars.isEmpty() || width <= 0) return null
            val left = dp(26).toFloat(); val bw = (width - left) / bars.size
            val i = ((x - left) / bw).toInt().coerceIn(0, bars.lastIndex)
            val b = bars[i]
            return Scrubber.Info(left + i * bw + bw / 2, emptyList(), listOf(Scrubber.Line(b.what), Scrubber.Line(MileageBuild.miKm(b.v), b.color)))
        }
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

    private fun chartCard(col: LinearLayout, dt: Data, s: MileageBuild.Setup, st: List<Step>, base: Double, bm: MileageBuild.Metrics, est: MileageBuild.Estimates, wDp: Int, ramp: MileageBuild.RampSim?,
                          inlinePlan: (LinearLayout, Int) -> Unit) {
        val c = card(col)
        label(c, "Weekly miles")
        tv(c, "Tap a step below to see its day-by-day plan", 12f, DIM, top = 2)
        val ys = MileageBuild.yearStats(dt.weeks, LocalDate.now())
        tv(c, if (ys != null) "Dashed: this year's average and peak week" else "Weekly run miles from your history, then the plan", 12f, DIM, top = 2)
        val bars = ArrayList<Bar>()
        val hist = dt.weeks.takeLast(10)
        hist.forEachIndexed { i, w -> bars += Bar(w.second, PAST, if (i % 4 == 0) MileageBuild.dateText(w.first) else null, false, what = "Week of ${MileageBuild.dateText(w.first)}") }
        val levels = MileageBuild.timeline(st, s)
        levels.forEachIndexed { i, l ->
            val hi = selStep >= 0 && l.kind == MileageBuild.WeekKind.STEP && l.step == selStep
            val color = when (l.kind) { MileageBuild.WeekKind.LIGHTER -> LIGHT; else -> GOOD }
            val kindText = when (l.kind) { MileageBuild.WeekKind.NOW -> "now"; MileageBuild.WeekKind.LIGHTER -> "lighter week"; MileageBuild.WeekKind.STEP -> "step ${l.step}" }
            bars += Bar(l.miles, color, if ((hist.size + i) % 4 == 0) MileageBuild.dateText(l.monday) else null, hi || selStep < 0, 130,
                what = "Week of ${MileageBuild.dateText(l.monday)} · $kindText")
        }
        val lines = ys?.let { listOf(HLine(it.first, "avg ${MileageBuild.mi(it.first)}"), HLine(it.second, "peak ${MileageBuild.mi(it.second)}")) } ?: emptyList()
        c.addView(WeeksChart(a, bars, lines), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(170)).apply { topMargin = dp(6) })
        for (step in st) {
            stepRow(c, step, s, base, bm, est, dt, ramp)
            if (step.index > 0 && step.index == selStep) inlinePlan(c, step.index)
        }
        if (st.size < 2) tv(c, "Raise the target above your week now to get steps.", 12f, DIM, top = 6)
    }

    /** The planned step (or the user's tuned version). */
    private fun planFor(dt: Data, week: MileageBuild.BaseWeek, s: MileageBuild.Setup, st: List<Step>, k: Int, base: Double): List<DayPlan> =
        userPlan[k] ?: MileageBuild.stepPlan(week, base, st, k, dt.est, s.capMin, s.runs)

    private fun stepRow(c: LinearLayout, step: Step, s: MileageBuild.Setup, base: Double, bm: MileageBuild.Metrics, est: MileageBuild.Estimates, dt: Data, ramp: MileageBuild.RampSim?) {
        val week = dt.week!!
        val plan = planFor(dt, week, s, MileageBuild.steps(base, s, week.monday), step.index, base)
        val pm = MileageBuild.planMetrics(plan, est)
        val on = step.index == selStep
        val o = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(if (on) R.drawable.chip_on else R.drawable.chip_off); setPadding(dp(10), dp(8), dp(10), dp(8))
            if (step.index > 0) setOnClickListener { selStep = if (on) -1 else step.index; selClosed = on; selDow = -1; redraw() }
        }
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val left = if (step.index == 0) "Now · from ${MileageBuild.dateText(step.start)}" else "${step.label} · from ${MileageBuild.dateText(step.start)}"
        r.addView(TextView(a).apply { text = left; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(TEXT) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(a).apply {
            text = "${MileageBuild.miKm(pm.miles)} · ${MileageBuild.timeText(pm.minutes)}" + if (step.index > 0) " ›" else ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(TEXT); gravity = Gravity.END
        })
        o.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val nums = ramp?.numbers?.firstOrNull { it.step == step.index }
        if (nums != null) {
            val sb = SpannableStringBuilder("End of step: Fitness ${nums.fitness.roundToInt()} · Fatigue ${nums.fatigue.roundToInt()} · Form ")
            val f = FormCalc.fmt(nums.form); val from = sb.length
            sb.append(f); sb.setSpan(ForegroundColorSpan(FormZone.of(nums.form).color), from, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append(" · Load ${nums.weeklyLoad.roundToInt()} a week")
            o.addView(TextView(a).apply { text = sb; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f); setTextColor(DIM); setPadding(0, dp(2), 0, 0) })
        }
        c.addView(o, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
    }

    // ---------------------------------------------------------------- Fitness view: chart, race morning, runs comparison

    /** Fitness / Fatigue over the ramp (Fitness blue, Fatigue purple, as on Today; dashed blue: Fitness on the plan as it is) and Form by zone below it. */
    private inner class FitChart(ctx: Context, val r: MileageBuild.RampSim, val race: LocalDate?) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private fun stroke(color: Int, w: Float, dash: Boolean = false) = p.apply {
            reset(); isAntiAlias = true; style = Paint.Style.STROKE; strokeWidth = w * d; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND; this.color = color
            pathEffect = if (dash) DashPathEffect(floatArrayOf(4f * d, 3.5f * d), 0f) else null
        }
        private fun dotted(color: Int = 0x449AA3B2) = p.apply {
            reset(); isAntiAlias = true; style = Paint.Style.STROKE; strokeWidth = 1f * d; this.color = color
            pathEffect = DashPathEffect(floatArrayOf(1.5f * d, 3f * d), 0f)
        }
        private fun text(color: Int, size: Float = 9f) = p.apply { reset(); isAntiAlias = true; style = Paint.Style.FILL; this.color = color; textSize = size * d }
        private fun withA(color: Int, al: Int) = (color and 0x00FFFFFF) or (al shl 24)
        private fun nice(range: Double): Double {
            val raw = range / 3; val mag = Math.pow(10.0, Math.floor(Math.log10(raw))); val n = raw / mag
            return mag * (if (n < 1.5) 1.0 else if (n < 3) 2.0 else if (n < 7) 5.0 else 10.0)
        }

        // what the last draw used, so the scrub reads the same lines
        private var gYT: ((Double) -> Float)? = null
        private var gYF: ((Double) -> Float)? = null
        init { Scrubber.attach(this, hold = true) { x, _ -> scrub(x) } }

        /** Hold and slide: the day under your finger, its Fitness, Fitness on the plan, Fatigue and Form. */
        private fun scrub(x: Float): Scrubber.Info? {
            val sr = r.sim; val n = sr.size
            val yT = gYT ?: return null; val yF = gYF ?: return null
            if (n < 2 || width <= 0) return null
            val left = 26f * d; val right = width - 2f * d
            val i = Scrubber.nearest(x, n, left, right)
            val fit = sr.ctl[i]; val fat = sr.atl[i]; val form = MileageBuild.formShown(fit, fat)
            val dots = ArrayList<Scrubber.Dot>(); val lines = ArrayList<Scrubber.Line>()
            lines += Scrubber.Line(MileageBuild.dateDow(sr.dates[i]))
            dots += Scrubber.Dot(yT(fit), FormColors.FITNESS); lines += Scrubber.Line("Fitness ${fit.roundToInt()}", FormColors.FITNESS)
            r.plan.ctl.getOrNull(i)?.let { pv ->
                dots += Scrubber.Dot(yT(pv), withA(FormColors.FITNESS, 0x99)); lines += Scrubber.Line("Fitness on the plan as it is ${pv.roundToInt()}", withA(FormColors.FITNESS, 0x99))
            }
            dots += Scrubber.Dot(yT(fat), FormColors.FATIGUE); lines += Scrubber.Line("Fatigue ${fat.roundToInt()}", FormColors.FATIGUE)
            val zc = FormZone.of(form).color
            dots += Scrubber.Dot(yF(form), zc); lines += Scrubber.Line("Form ${FormCalc.fmt(form)}", zc)
            return Scrubber.Info(left + i * (right - left) / (n - 1), dots, lines)
        }

        override fun onDraw(c: Canvas) {
            val sr = r.sim; val n = sr.size
            if (n < 2) return
            val w = width.toFloat(); val h = height.toFloat()
            val left = 26f * d; val right = w - 2f * d
            val axis = 13f * d
            val top = RectF(left, 14f * d, right, (h - axis) * 0.62f)
            val frm = RectF(left, top.bottom + 8f * d, right, h - axis)
            fun x(i: Int) = left + i * (right - left) / (n - 1)
            val fit = sr.ctl; val fat = sr.atl; val planC = r.plan.ctl.take(n)
            // ---- Fitness / Fatigue panel
            var lo = minOf(fit.min(), fat.min(), planC.min()); var hi = maxOf(fit.max(), fat.max(), planC.max())
            if (hi - lo < 4.0) { val mid = (hi + lo) / 2; lo = mid - 2.0; hi = mid + 2.0 }
            val mg = (hi - lo) * 0.08; lo -= mg; hi += mg
            fun yT(v: Double) = (top.bottom - (v - lo) / (hi - lo) * top.height()).toFloat()
            run { val l0 = lo; val h0 = hi; val tb = top.bottom; val th = top.height(); gYT = { v -> (tb - (v - l0) / (h0 - l0) * th).toFloat() } }
            val step = nice(hi - lo)
            var g = Math.ceil(lo / step) * step
            while (g <= hi) {
                val y = yT(g)
                if (y > top.top + 4f * d && y < top.bottom - 2f * d) { c.drawLine(left, y, right, y, dotted()); c.drawText(g.roundToInt().toString(), 0f, y + 3.5f * d, text(FAINT)) }
                g += step
            }
            val line = Path(); fit.forEachIndexed { i, v -> if (i == 0) line.moveTo(x(i), yT(v)) else line.lineTo(x(i), yT(v)) }
            val fill = Path(line).apply { lineTo(x(n - 1), top.bottom); lineTo(x(0), top.bottom); close() }
            c.drawPath(fill, p.apply {
                reset(); isAntiAlias = true; style = Paint.Style.FILL
                shader = LinearGradient(0f, top.top, 0f, top.bottom, withA(FormColors.FITNESS, 0x70), withA(FormColors.FITNESS, 0x00), Shader.TileMode.CLAMP)
            })
            val planPath = Path(); planC.forEachIndexed { i, v -> if (i == 0) planPath.moveTo(x(i), yT(v)) else planPath.lineTo(x(i), yT(v)) }
            c.drawPath(planPath, stroke(withA(FormColors.FITNESS, 0x99), 1.5f, dash = true))
            c.drawPath(line, stroke(FormColors.FITNESS, 1.8f))
            val fatPath = Path(); fat.forEachIndexed { i, v -> if (i == 0) fatPath.moveTo(x(i), yT(v)) else fatPath.lineTo(x(i), yT(v)) }
            c.drawPath(fatPath, stroke(FormColors.FATIGUE, 1.5f))
            // ---- Form panel
            val forms = List(n) { MileageBuild.formShown(fit[it], fat[it]) }
            var flo = minOf(forms.min(), 0.0); var fhi = maxOf(forms.max(), 0.0)
            if (fhi - flo < 4.0) { val mid = (fhi + flo) / 2; flo = mid - 2.0; fhi = mid + 2.0 }
            val fm = (fhi - flo) * 0.08; flo -= fm; fhi += fm
            fun yF(v: Double) = (frm.bottom - (v - flo) / (fhi - flo) * frm.height()).toFloat()
            run { val l0 = flo; val h0 = fhi; val fb = frm.bottom; val fh = frm.height(); gYF = { v -> (fb - (v - l0) / (h0 - l0) * fh).toFloat() } }
            for (z in FormZone.entries) {
                val zt = yF(minOf(z.upper, fhi)).coerceIn(frm.top, frm.bottom); val zb = yF(maxOf(z.lower, flo)).coerceIn(frm.top, frm.bottom)
                if (zb - zt < 0.5f) continue
                c.drawRect(frm.left, zt, frm.right, zb, p.apply { reset(); style = Paint.Style.FILL; color = withA(z.color, 0x24) })
            }
            c.drawLine(left, yF(0.0), right, yF(0.0), p.apply {
                reset(); isAntiAlias = true; style = Paint.Style.STROKE; strokeWidth = 1f * d; color = 0x669AA3B2; pathEffect = DashPathEffect(floatArrayOf(3f * d, 3f * d), 0f)
            })
            for (t in listOf(-30.0, -10.0, 5.0, 25.0)) {
                if (t <= flo || t >= fhi) continue
                c.drawLine(left, yF(t), right, yF(t), dotted())
                c.drawText((if (t > 0) "+${t.toInt()}" else "${t.toInt()}") + FormCalc.unit, 0f, yF(t) + 3.5f * d, text(FAINT))
            }
            c.drawText("0", 0f, yF(0.0) + 3.5f * d, text(FAINT))
            for (i in 1 until n) c.drawLine(x(i - 1), yF(forms[i - 1]), x(i), yF(forms[i]), stroke(FormZone.of(forms[i]).color, 1.5f))
            // ---- step starts and the race
            var lastEnd = -1f
            for (stp in r.steps.drop(1)) {
                val i = sr.index(stp.start)
                if (i < 0) continue
                val xx = x(i)
                c.drawLine(xx, top.top, xx, frm.bottom, dotted(0x889AA3B2.toInt()))
                val tp = text(DIM)
                if (xx - 1f * d > lastEnd) { c.drawText(stp.label, xx + 2f * d, 10f * d, tp); lastEnd = xx + 2f * d + tp.measureText(stp.label) + 3f * d }
            }
            if (race != null) {
                val i = sr.index(race).takeIf { it >= 0 } ?: sr.index(race.minusDays(1)).takeIf { it >= 0 }
                if (i != null) {
                    val xx = x(i)
                    c.drawLine(xx, top.top, xx, frm.bottom, stroke(WARN, 1.2f))
                    val dp0 = p.apply { reset(); isAntiAlias = true; style = Paint.Style.FILL; color = WARN }
                    c.drawCircle(xx, yT(fit[i]), 3f * d, dp0)
                    val tp = text(WARN)
                    if (xx > w * 0.8f) { tp.textAlign = Paint.Align.RIGHT; c.drawText("race", xx - 3f * d, 10f * d, tp) } else c.drawText("race", xx + 3f * d, 10f * d, tp)
                }
            }
            // ---- dates along the bottom
            val gs = if (n > 160) 56 else 28
            var i = 0
            val tp = text(FAINT); tp.textAlign = Paint.Align.CENTER
            while (i < n) {
                val lbl = MileageBuild.dateText(sr.dates[i]); val xx = x(i)
                if (xx - tp.measureText(lbl) / 2 > 0 && xx + tp.measureText(lbl) / 2 < w) c.drawText(lbl, xx, h - 2f * d, tp)
                i += gs
            }
        }
    }

    private fun spans(vararg parts: Pair<String, Int>): CharSequence {
        val sb = SpannableStringBuilder()
        for ((t, col) in parts) { val from = sb.length; sb.append(t); sb.setSpan(ForegroundColorSpan(col), from, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        return sb
    }

    private fun runsShort(m: MileageBuild.RunsMode) = when (m) {
        MileageBuild.RunsMode.ONE -> "One a day"; MileageBuild.RunsMode.DOUBLE1 -> "Double ×1"; MileageBuild.RunsMode.DOUBLE2 -> "Doubles ×2"
        MileageBuild.RunsMode.SIX -> "6 days"; MileageBuild.RunsMode.SEVEN -> "7 days"
    }

    private fun fitnessCard(
        col: LinearLayout, dt: Data, week: MileageBuild.BaseWeek, s: MileageBuild.Setup, st: List<Step>, base: Double,
        est: MileageBuild.Estimates, snap: Snapshot, today: LocalDate, ramp: MileageBuild.RampSim,
    ) {
        val c = card(col)
        label(c, "Fitness, Fatigue and Form")
        tv(c, "The whole ramp with your Runs choice, to four weeks after it. Form is shown as on Today.", 12f, DIM, top = 2)
        val morning = runCatching { MileageBuild.raceMorning(snap.races, today, ramp) }.getOrNull()
        c.addView(FitChart(a, ramp, morning?.date), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(230)).apply { topMargin = dp(6) })
        tv(c, spans("━ Fitness  " to FormColors.FITNESS, "┅ Fitness on the plan as it is  " to DIM, "━ Fatigue  " to FormColors.FATIGUE, "┆ step starts" to DIM) , 11f, DIM, top = 4)
        tv(c, "Per-step numbers (end of each step) are in the step list above.", 11f, FAINT, top = 2)
        // Race morning
        if (morning != null) {
            label(c, "Race morning · ${morning.race.name} · ${MileageBuild.dateDow(morning.date)}", top = 12)
            tv(c, "The end of the day before the race, with this build and on the plan as it is.", 11f, FAINT, top = 2)
            val rt = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
            tile(rt, "Fitness", "${morning.fitness.roundToInt()}", "plan ${morning.planFitness.roundToInt()} · ${WhatIf.signed1(morning.fitness - morning.planFitness)}")
            tile(rt, "Fatigue", "${morning.fatigue.roundToInt()}", "plan ${morning.planFatigue.roundToInt()}")
            tile(rt, "Form", FormCalc.fmt(morning.form), "${FormZone.of(morning.form).label.removeSuffix(" zone")} · plan ${FormCalc.fmt(morning.planForm)}", FormZone.of(morning.form).color)
            c.addView(rt, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        }
        // Compare runs
        label(c, "Compare runs", top = 12)
        tv(c, "Same weekly miles each time; only how the time is spread over the week changes. Tap a row to use it.", 11f, FAINT, top = 2)
        fun cells(parent: LinearLayout, a0: CharSequence, a1: CharSequence, a2: CharSequence, a3: CharSequence, sp: Float, color: Int) {
            val l = listOf(a0, a1, a2, a3)
            l.forEachIndexed { i, t ->
                parent.addView(TextView(a).apply { text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color); gravity = if (i == 0) Gravity.START else Gravity.END },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, if (i == 0) 1.3f else 1f))
            }
        }
        val head = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(10), dp(6), dp(10), 0) }
        cells(head, "Runs", "Fitness vs plan", "Biggest 28-day rise", "Form, last week", 11f, DIM)
        c.addView(head)
        for (m in MileageBuild.runsOptions(week)) {
            val rs = if (m == s.runs) ramp else runCatching {
                MileageBuild.simulateRamp(snap, today, week, base, s.copy(runs = m), est) { k -> MileageBuild.stepPlan(week, base, st, k, est, s.capMin, m) }
            }.getOrNull()
            val rr = MileageBuild.runsRow(m, rs)
            val on = m == s.runs
            val r = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(if (on) R.drawable.chip_on else R.drawable.chip_off); setPadding(dp(10), dp(8), dp(10), dp(8))
                setOnClickListener { if (!on) saveSetup(s.copy(runs = m)) }
            }
            val rise = rr.max28
            val fa = rr.formAvg
            val fx = rr.formExit
            cells(r, runsShort(m), rr.fitnessVsPlan?.let { WhatIf.signed1(it) } ?: "–",
                if (rise != null) spans(WhatIf.signed1(rise) to (if (rise > MileageBuild.SAFE_HIGH) WARN else TEXT)) else "–",
                if (fa != null) spans(FormCalc.fmt(fa) to (if (fx != null) WARN else FormZone.of(fa).color)) else "–", 12f, TEXT)
            c.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
            if (fx != null) tv(c, "⚠ ${MileageBuild.formExitText(fx)}", 11f, WARN, top = 2)
        }
        tv(c, "Fitness vs plan: at the end of the ramp. Biggest 28-day rise: safe up to +${MileageBuild.SAFE_HIGH.toInt()}. Form: average of the ramp's last week; amber when Form leaves the grey zone (−10 to +5) at any point of the ramp.", 11f, FAINT, top = 4)
    }

    // ---------------------------------------------------------------- tune a step

    private class DBar(val baseMin: Int, val addMin: Int, val color: Int, val rest: Boolean, val sel: Boolean, val extraMin: Int = 0)

    private inner class DayBars(ctx: Context, val bars: List<DBar>, val tap: (Int) -> Unit) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val bottom = h - dp(16); val top = dp(18).toFloat()
            val maxM = max(bars.maxOfOrNull { it.baseMin + it.addMin + it.extraMin } ?: 60, 60).toFloat()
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
                val main = b.baseMin + b.addMin
                if (b.extraMin > 0) {
                    // a second (or added) easy run: its own part, stacked above the day's run
                    val yTop = y(main + b.extraMin); val yBot = if (main > 0) y(main) - 2 * d else bottom
                    p.style = Paint.Style.FILL; p.color = GOOD
                    c.drawRoundRect(RectF(x0, yTop, x1, yBot), 3 * d, 3 * d, p)
                    if (yBot - yTop >= 14 * d) {
                        p.color = 0xFF0B0D12.toInt(); p.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        c.drawText("2nd", (x0 + x1) / 2, (yTop + yBot) / 2 + sp(4f), p)
                        p.typeface = Typeface.DEFAULT
                    }
                }
                val tot = main + b.extraMin
                if (b.sel) {
                    p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f * d; p.color = BLUE
                    c.drawRoundRect(RectF(x0 - 3 * d, y(tot) - 16 * d, x1 + 3 * d, bottom + 2 * d), 5 * d, 5 * d, p)
                }
                p.style = Paint.Style.FILL; p.color = TEXT
                c.drawText(if (tot > 0) MileageBuild.timeText(tot) else "rest", (x0 + x1) / 2, y(tot) - 5 * d, p)
                p.color = DIM; c.drawText(MileageBuild.dayName(i).take(1), (x0 + x1) / 2, bottom + sp(12f), p)
            }
        }
        // A quick tap still picks the day (the scrubber hands a tap to this view's click listener); hold and slide reads the days.
        private var downX = 0f
        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) downX = e.x
            return super.dispatchTouchEvent(e)
        }
        init {
            setOnClickListener { if (width > 0 && bars.isNotEmpty()) tap((downX / width * bars.size).toInt().coerceIn(0, bars.size - 1)) }
            Scrubber.attach(this, hold = true) { x, _ -> scrub(x) }
        }
        /** Hold and slide: the day under your finger, its run and what the step adds. */
        private fun scrub(x: Float): Scrubber.Info? {
            if (bars.isEmpty() || width <= 0) return null
            val bw = width.toFloat() / bars.size
            val i = (x / bw).toInt().coerceIn(0, bars.lastIndex)
            val b = bars[i]
            val tot = b.baseMin + b.addMin + b.extraMin
            val lines = mutableListOf(Scrubber.Line("${MileageBuild.dayName(i)} · ${if (tot > 0) MileageBuild.timeText(tot) else "rest"}"))
            if (b.baseMin > 0) lines += Scrubber.Line("Run ${MileageBuild.timeText(b.baseMin)}", b.color)
            if (b.addMin > 0) lines += Scrubber.Line("+${b.addMin}m added easy", b.color)
            if (b.extraMin > 0) lines += Scrubber.Line("2nd run ${MileageBuild.timeText(b.extraMin)}", GOOD)
            return Scrubber.Info(i * bw + bw / 2, emptyList(), lines)
        }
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
        bm: MileageBuild.Metrics, est: MileageBuild.Estimates, snap: Snapshot?, today: LocalDate, wDp: Int, nested: Boolean = false,
    ) {
        val step = st[k]
        val plan = planFor(dt, week, s, st, k, base)
        // nested: sits under its step row inside the step list's card; otherwise a card of its own
        val c = if (nested) LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(4), dp(8), dp(4), dp(4))
            col.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        } else card(col)
        label(c, "Step $k · ${MileageBuild.dateText(step.start)} – ${MileageBuild.dateText(MileageBuild.stepEnd(step))}")
        tv(c, "${step.label} on your week now (the plan as written). Tap a day to tune it.", 12f, DIM, top = 2)
        val bars = plan.map { p -> DBar(p.baseMin + p.repDeltaMin, p.addMin, p.base?.let { segColor(it.seg) } ?: FAINT, p.base == null, p.dow == selDow, p.extraMin) }
        c.addView(DayBars(a, bars) { i -> selDow = if (selDow == i) -1 else i; redraw() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150)).apply { topMargin = dp(6) })
        tv(c, "● Easy  ● E-Steady / long  ● SubT   ┆ added easy" + if (plan.any { it.extraMin > 0 }) "   ■ 2nd run" else "", 11f, DIM, top = 4)
        fun edit(i: Int, f: (DayPlan) -> DayPlan) {
            userPlan[k] = plan.mapIndexed { j, p -> if (j == i) f(p) else p }; redraw()
        }
        val sel = plan.getOrNull(selDow)
        if (sel != null) {
            val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(TILE); setPadding(dp(12), dp(10), dp(12), dp(10)) }
            val b = sel.base
            label(box, "${MileageBuild.dayName(sel.dow)} · ${b?.seg?.label ?: "rest"}")
            if (b == null && sel.extraMin == 0) tv(box, "A rest day stays a rest day unless the Runs setting adds an easy run here.", 12f, DIM, top = 4)
            if (b != null) {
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
            if (sel.extraMin > 0) {
                val ec = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                val canLess = sel.extraMin > MileageBuild.EXTRA_FLOOR
                ec.addView(pill("−5m", if (canLess) TEXT else FAINT) { if (canLess) edit(sel.dow) { it.copy(extraMin = it.extraMin - 5) } })
                ec.addView(TextView(a).apply { text = MileageBuild.timeText(sel.extraMin); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(TEXT); setPadding(dp(10), 0, dp(10), 0)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
                val canMore = sel.extraMin + 5 <= MileageBuild.EASY_DAY_MAX
                ec.addView(pill("+5m", if (canMore) TEXT else FAINT) { if (canMore) edit(sel.dow) { it.copy(extraMin = it.extraMin + 5) } })
                row(box, if (b == null) "Added run (easy)" else "2nd run (easy, evening)", ec, divider = false)
            }
            c.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        }
        // Tiles
        val pm = MileageBuild.planMetrics(plan, est)
        val extra = DoubleArray(7) { MileageBuild.extraLoad(plan[it], est) }
        val sim = snap?.let { runCatching { MileageBuild.simulateStep(it, today, week, step.start, extra) }.getOrNull() }
        val r1 = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        tile(r1, "Miles", MileageBuild.miKm(pm.miles), signedMi(pm.miles - bm.miles) + " mi (" + signedMi((pm.miles - bm.miles) * Fmt.KM_PER_MI) + " km)", if (pm.miles >= bm.miles) GOOD else WARN)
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
        val events = MileageBuild.buildPush(plan, dt.originals, mondays) { TravelStore.isTravelling(a, it) }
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
            .setMessage(LoadImpactUi.message("${step.label}: new planned runs from $first to $last, each a copy of a session on your plan with easy time added (or the rep change you tuned)." +
                (if (events.any { it.replaces == null }) " A second or added easy run is its own new session (evening start for a second run)." else "") + "\n\n" +
                "Nothing on intervals.icu is changed or removed. The old sessions stay until you remove them in the review that follows; you can undo the push there.",
                pushImpact(events)))
            .setPositiveButton("Add ${events.size}") { _, _ -> doPush(creds, step, events) }
            .setNegativeButton("Cancel", null).show()
    }

    /** Sessions of the push that land this week, at the easy-run rate (they sit beside the old ones until the review removes those): an estimate. */
    private fun pushImpact(events: List<MileageBuild.NewEvent>): String? {
        val snap = LoadImpactUi.snapshot(a)
        val plan = LoadImpact.Plan(events.mapNotNull { e ->
            val d = runCatching { LocalDate.parse(e.date) }.getOrNull() ?: return@mapNotNull null
            LoadImpact.Change(d, LoadImpact.easyRunLoad(snap, e.movingSec / 60))
        }, true)
        return LoadImpactUi.line(a, plan)
    }

    private fun doPush(creds: Credentials, step: Step, events: List<MileageBuild.NewEvent>) = PreviewAsk.gate(a) { pushNow(creds, step, events) }

    private fun pushNow(creds: Credentials, step: Step, events: List<MileageBuild.NewEvent>) {
        pushing = true; redraw()
        Thread {
            val api = IcuApi(creds)
            val made = ArrayList<MileageBuild.Pushed>()
            var err: String? = null
            // copies of originals removed in an earlier review stay in the record, so they can still be put back
            val earlier = Prefs.buildPush(a)?.removed.orEmpty()
            for (e in events) {
                try {
                    val id = api.createBuildEvent(e)
                    made += MileageBuild.Pushed(id, e.replaces, e.date, e.origLabel, e.newLabel)
                    // saved after every event, so Undo can always remove exactly what exists
                    Prefs.saveBuildPush(a, MileageBuild.PushRecord(step.label, System.currentTimeMillis(), made.toList(), true, earlier))
                } catch (ex: Exception) { err = ErrText.shown("BuildUi", ex); break }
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

    /** After the review removed the old sessions: what Undo push will do, and the button. */
    private fun undoCard(col: LinearLayout, rec: MileageBuild.PushRecord) {
        val c = card(col)
        label(c, "Last push")
        tv(c, "${rec.items.size} new session${if (rec.items.size == 1) "" else "s"} added, ${rec.removed.size} old one${if (rec.removed.size == 1) "" else "s"} removed in the review. " +
            "Undo puts the old ones back and removes the new ones.", 12f, DIM, top = 2)
        button(c, "Undo push", false, busy == null) { confirmUndo(rec) }
        busy?.let { tv(c, it, 12f, DIM, top = 6) }
    }

    private fun confirmRemove(rec: MileageBuild.PushRecord, ids: List<Long>) {
        val creds = Prefs.credentials(a) ?: return
        AlertDialog.Builder(a).setTitle("Remove ${ids.size} planned session${if (ids.size == 1) "" else "s"} from intervals.icu?")
            .setMessage("Only the ticked old sessions come off your intervals.icu calendar. The new ones stay, and so does everything else. " +
                "A full copy of each is saved first, and Undo push puts them back.")
            .setPositiveButton("Remove ${ids.size}") { _, _ -> PreviewAsk.gate(a) {
                busy = "Removing…"; redraw()
                Thread {
                    val api = IcuApi(creds)
                    val reader = GymIcu(creds)
                    val gone = HashSet<Long>(); var err: String? = null
                    var cur = rec
                    for (id in ids) {
                        try {
                            // the event's full JSON is saved (committed) before it is deleted; if it can't be read nothing is deleted
                            val json = reader.getEvent(id).toString()
                            cur = cur.copy(removed = cur.removed.filter { it.origId != id } + MileageBuild.Removed(id, json))
                            Prefs.saveBuildPush(a, cur)
                            try { api.deleteEvent(id) } catch (ex: Exception) {
                                cur = cur.copy(removed = cur.removed.filter { it.origId != id }); Prefs.saveBuildPush(a, cur); throw ex
                            }
                            gone += id
                        } catch (ex: Exception) { err = ErrText.shown("BuildUi", ex); break }
                    }
                    // everything stays in the record (with the saved copies); the review is over once nothing is left to review
                    val left = cur.items.map { if (it.origId in gone) it.copy(origId = null) else it }
                    Prefs.saveBuildPush(a, cur.copy(items = left, reviewing = left.any { it.origId != null }))
                    a.runOnUiThread {
                        busy = null
                        Toast.makeText(a, if (err == null) "Removed ${gone.size}" else "Removed ${gone.size}, then stopped: $err", Toast.LENGTH_LONG).show()
                        if (err == null) { userPlan.clear(); data = null }
                        changed(); redraw()
                    }
                }.start()
            } }.setNegativeButton("Cancel", null).show()
    }

    private fun confirmUndo(rec: MileageBuild.PushRecord) {
        val creds = Prefs.credentials(a) ?: return
        val ids = MileageBuild.undoIds(rec)
        AlertDialog.Builder(a).setTitle("Undo the push?")
            .setMessage("Deletes the ${ids.size} session${if (ids.size == 1) "" else "s"} this app added, and only those." +
                (if (rec.removed.isNotEmpty()) " The ${rec.removed.size} old session${if (rec.removed.size == 1) "" else "s"} you removed in the review ${if (rec.removed.size == 1) "is" else "are"} put back first." else " Your original sessions stay as they are."))
            .setPositiveButton("Undo") { _, _ -> PreviewAsk.gate(a) {
                busy = "Undoing…"; redraw()
                Thread {
                    val api = IcuApi(creds)
                    val gone = HashSet<Long>(); val back = HashSet<Long>(); var err: String? = null
                    // the old sessions first, so the calendar is never missing both; one that is already back is not added twice
                    for (r in rec.removed) {
                        try {
                            if (!api.eventExists(r.origId)) api.restoreEvent(JSONObject(r.json))
                            back += r.origId
                        } catch (ex: Exception) { err = ErrText.shown("BuildUi", ex); break }
                    }
                    if (err == null) for (id in ids) { try { api.deleteEvent(id); gone += id } catch (ex: Exception) { err = ErrText.shown("BuildUi", ex); break } }
                    if (err == null) Prefs.saveBuildPush(a, null)
                    else Prefs.saveBuildPush(a, rec.copy(items = rec.items.filter { it.newId !in gone }, removed = rec.removed.filter { it.origId !in back }))
                    a.runOnUiThread {
                        busy = null
                        Toast.makeText(a, if (err == null) "Undone: ${gone.size} removed" else "Removed ${gone.size}, then stopped: $err", Toast.LENGTH_LONG).show()
                        if (err == null) { userPlan.clear(); data = null }
                        changed(); redraw()
                    }
                }.start()
            } }.setNegativeButton("Cancel", null).show()
    }
}
