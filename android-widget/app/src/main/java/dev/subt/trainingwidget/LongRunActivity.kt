package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The four long-run pages (Fitness › Long runs = Durability, Fitness › Engine, Fueling, Effort) and the after-run prompt page the
 * notification opens. Numbers intervals.icu supplies (decoupling, RPE, session RPE, carbs, load, Form, power curves, CP) are its own;
 * the rest comes from each run's streams ([LongRunMath]). A number without its data is hidden, never made up.
 */
class LongRunActivity : Activity() {
    companion object {
        const val EXTRA_PAGE = "page"
        const val EXTRA_ID = "activity_id"
        const val PAGE_DURABILITY = "durability"
        const val PAGE_ENGINE = "engine"
        const val PAGE_FUELING = "fueling"
        const val PAGE_EFFORT = "effort"
        const val PAGE_LOG = "log"

        fun intent(ctx: Context, page: String, id: String? = null): Intent =
            Intent(ctx, LongRunActivity::class.java).putExtra(EXTRA_PAGE, page).putExtra(EXTRA_ID, id)

        fun open(ctx: Context, page: String, id: String? = null) =
            ctx.startActivity(intent(ctx, page, id).apply { if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })

        /** The links on the Fitness page. */
        fun fitnessLinks(a: Activity, col: LinearLayout) {
            val c = LrUi.card(col)
            listOf(PAGE_DURABILITY to "Long runs · durability ›", PAGE_ENGINE to "Engine · 5-min power ›", PAGE_FUELING to "Fueling ›", PAGE_EFFORT to "Effort · RPE ›").forEachIndexed { i, (p, t) ->
                LrUi.text(c, t, Ui.BODY, LrUi.TEXT, top = if (i == 0) 0 else 10).setOnClickListener { open(a, p) }
            }
        }
    }

    private lateinit var col: LinearLayout
    private var page = PAGE_DURABILITY
    private var runId: String? = null
    private var status: String? = null
    private var loading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = intent?.getStringExtra(EXTRA_PAGE) ?: PAGE_DURABILITY
        runId = intent?.getStringExtra(EXTRA_ID)
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(LrUi.dp(this@LongRunActivity, 12), LrUi.dp(this@LongRunActivity, 12), LrUi.dp(this@LongRunActivity, 12), LrUi.dp(this@LongRunActivity, 24)) }
        sv.addView(col)
        setContentView(sv)
        render()
        load()
    }

    /** Reads what the page needs from intervals.icu in the background, then draws again. */
    private fun load() {
        val creds = Prefs.credentials(this) ?: return
        if (loading) return
        loading = true
        val app = applicationContext
        val p = page; val id = runId
        Thread {
            var msg: String? = null
            if (LongRunStore.runsAgeMs(app) > 30 * 60_000L) runCatching { LongRunStore.refreshRuns(app, creds) }.onFailure { msg = "Couldn't read intervals.icu: ${it.message ?: it.javaClass.simpleName}" }
            when (p) {
                PAGE_DURABILITY -> {
                    runOnUiThread { status = "Reading long-run streams from intervals.icu…"; if (!isFinishing) render() }
                    runCatching { LongRunStore.backfill(app, creds, LongRunStore.weight(app), max = 12) }
                }
                PAGE_ENGINE -> if (System.currentTimeMillis() - LongRunStore.engine(app).first > 6 * 3600_000L)
                    runCatching { LongRunStore.saveEngine(app, LongRunStore.fetchFiveMinWeekly(creds)) }.onFailure { msg = "Couldn't read power curves: ${it.message ?: it.javaClass.simpleName}" }
                // read the run again: RPE from the watch may have arrived since the notice, and then it isn't asked
                PAGE_LOG -> if (id != null)
                    runCatching { LongRunStore.mergeRuns(app, listOf(LongRunStore.rowOf(GymIcu(creds).getActivity(id)))) }.onFailure { msg = "Couldn't read this run: ${it.message ?: it.javaClass.simpleName}" }
            }
            runOnUiThread { loading = false; status = msg; if (!isFinishing) render() }
        }.start()
    }

    // ---------------------------------------------------------------- blocks

    private fun header(title: String, sub: String) {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, LrUi.dp(this@LongRunActivity, 10)) }
        r.addView(TextView(this).apply { text = "‹"; textSize = 28f; setTextColor(LrUi.TEXT); setPadding(LrUi.dp(this@LongRunActivity, 4), 0, LrUi.dp(this@LongRunActivity, 14), 0); setOnClickListener { finish() } })
        val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        t.addView(TextView(this).apply { text = title; textSize = 19f; setTextColor(LrUi.TEXT); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
        if (sub.isNotEmpty()) t.addView(TextView(this).apply { text = sub; textSize = 13f; setTextColor(LrUi.DIM) })
        r.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(r)
        status?.let { LrUi.text(col, it, Ui.SMALL, LrUi.FAINT).setPadding(0, 0, 0, LrUi.dp(this, 8)) }
    }

    private fun title(c: LinearLayout, t: String) = LrUi.text(c, t, Ui.LEAD, LrUi.TEXT, bold = true)

    private fun chart(c: LinearLayout, v: android.view.View) =
        c.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = LrUi.dp(this@LongRunActivity, 10) })

    private fun pt(r: LongRunStore.RunRow, v: Double) = LrTrend.Pt(v, "${LrUi.dayLabel(r.date)} · ${r.name}", r.id, r.name)

    private fun render() {
        col.removeAllViews()
        when (page) {
            PAGE_ENGINE -> engine()
            PAGE_FUELING -> fueling()
            PAGE_EFFORT -> effort()
            PAGE_LOG -> logPage()
            else -> durability()
        }
    }

    private fun recentLong(weeks: Long = 8): List<LongRunStore.RunRow> {
        val cut = LocalDate.now().minusWeeks(weeks).toString()
        return LongRunStore.runs(this).filter { it.isLong && it.date >= cut }
    }

    // ---------------------------------------------------------------- Durability (Fitness › Long runs)

    private fun durability() {
        header("Durability", "Fitness › Long runs · last 8 weeks")
        val longs = recentLong()
        val kg = LongRunStore.weight(this)
        val mets = longs.associate { it.id to LongRunStore.metricsFor(this, it.id) }

        val c1 = LrUi.card(col)
        title(c1, "Best 5-min power, fresh vs tired")
        val d = LongRunMath.durability(mets.values.filterNotNull().map { m ->
            Triple(m.optDouble("b0").takeUnless { it.isNaN() }, m.optDouble("b10").takeUnless { it.isNaN() }, m.optDouble("b20").takeUnless { it.isNaN() })
        })
        when {
            kg == null -> LrUi.text(c1, "Needs your weight in intervals.icu (work done is counted in kJ per kg).", Ui.BODY_S, LrUi.DIM, top = 6)
            d == null -> LrUi.text(c1, if (longs.isEmpty()) "No runs of 90 min or more in the last 8 weeks." else "No power on your long runs yet.", Ui.BODY_S, LrUi.DIM, top = 6)
            else -> {
                chart(c1, LrBars(this, listOf(Triple("fresh", d.fresh, LrUi.BLUE), Triple("after 10 kJ/kg", d.t10, LrUi.WARN), Triple("after 20 kJ/kg", d.t20, LrUi.BAD))))
                LrUi.text(c1, LongRunMath.dropText(d), Ui.BODY_S, LrUi.WARN, top = 6)
                LrUi.text(c1, "Best 5 min starting after that much work (power × time ÷ weight). Running costs about 1.6 kJ/kg per mile (1 kJ/kg per km).", Ui.SMALL, LrUi.FAINT, top = 4)
            }
        }

        val dd = longs.mapNotNull { r -> mets[r.id]?.let { LongRunStore.earlyLateOf(it).dutyDrift }?.let { r to it } }
        if (dd.isNotEmpty()) {
            val c2 = LrUi.card(col)
            title(c2, "Late-run duty factor drift (same power)")
            chart(c2, LrTrend(this, dd.map { pt(it.first, it.second) }, LrUi.PURPLE) { "${LongRunMath.sgn1(it)} pts" })
            val now = dd.last(); val then = dd.first()
            val better = now.second <= then.second
            LrUi.text(c2, "${LongRunMath.sgn1(now.second)} pts now" + (if (dd.size > 1) " vs ${LongRunMath.sgn1(then.second)} in ${LrUi.month(then.first.date)}" else "") + " · lower is better",
                Ui.BODY_S, if (better) LrUi.GOOD else LrUi.WARN, top = 6)
            LrUi.text(c2, "Duty factor = ground contact × cadence. Last 20% minus first 20%, at matched power (±5%), flat stretches.", Ui.SMALL, LrUi.FAINT, top = 4)
        } else if (mets.values.any { it != null }) {
            LrUi.text(col, "Duty factor drift is hidden: your long runs in intervals.icu have no ground-contact stream.", Ui.SMALL, LrUi.FAINT).setPadding(0, 0, 0, LrUi.dp(this, 10))
        }

        val dec = longs.filter { it.decoupling != null }
        val c3 = LrUi.card(col)
        title(c3, "Decoupling (intervals.icu) on long runs")
        if (dec.isEmpty()) LrUi.text(c3, "intervals.icu has no decoupling on your recent long runs.", Ui.BODY_S, LrUi.DIM, top = 6)
        else {
            chart(c3, LrTrend(this, dec.map { pt(it, it.decoupling!!) }, LrUi.GOOD) { String.format(Locale.US, "%.1f%%", it) })
            val last = dec.last()
            LrUi.text(c3, String.format(Locale.US, "%.1f%% last %s · under 5%% = durable", last.decoupling!!, LrUi.dayLabel(last.date).substringBefore(' ')),
                Ui.BODY_S, if ((last.decoupling ?: 0.0) < 5) LrUi.GOOD else LrUi.WARN, top = 6)
        }
    }

    // ---------------------------------------------------------------- Engine (Fitness › Engine)

    private fun engine() {
        header("Engine", "Fitness › Engine · from intervals.icu power curves")
        val (at, pts) = LongRunStore.engine(this)
        val c = LrUi.card(col)
        title(c, "5-min power (≈ VO2max output)")
        if (pts.isEmpty()) {
            LrUi.text(c, if (at == 0L || loading) "Reading intervals.icu power curves…" else "intervals.icu has no run power curve yet.", Ui.BODY_S, LrUi.DIM, top = 6)
        } else {
            val now = pts.last().second
            val kg = LongRunStore.weight(this)
            val change = if (pts.size > 1) now - pts.first().second else null
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM; setPadding(0, LrUi.dp(this@LongRunActivity, 6), 0, 0) }
            row.addView(TextView(this).apply { text = "${now.roundToInt()} W"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f); setTextColor(LrUi.TEXT); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
            val sub = listOfNotNull(kg?.let { String.format(Locale.US, "%.2f W/kg", now / it) },
                change?.let { (if (it >= 0) "↑ " else "↓ ") + "${Math.abs(it).roundToInt()} W in 6 wk" }).joinToString("  ")
            row.addView(TextView(this).apply { text = sub; setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY_S); setTextColor(if ((change ?: 0.0) >= 0) LrUi.GOOD else LrUi.WARN); setPadding(LrUi.dp(this@LongRunActivity, 10), 0, 0, LrUi.dp(this@LongRunActivity, 6)) })
            c.addView(row)
            if (pts.size > 1) chart(c, LrTrend(this, pts.map { LrTrend.Pt(it.second, "42 days to ${LrUi.dayLabel(it.first)}") }, LrUi.BLUE) { "${it.roundToInt()} W" })
            val cp = LongRunStore.cp(this)
            if (cp != null && cp > 0) {
                val r = now / cp
                LrUi.text(c, String.format(Locale.US, "5-min ÷ CP = %.2f · %s", r, LongRunMath.ratioNote(r)), Ui.BODY_S, LrUi.DIM, top = 6)
                LrUi.text(c, "CP ${cp.roundToInt()} W (the CP the app uses) · best 5 min of each 42 days", Ui.SMALL, LrUi.FAINT, top = 2)
            }
        }
        // running effectiveness lives on the Mechanics page: a pointer only, no second copy of it here
        val m = LrUi.card(col)
        title(m, "Running effectiveness")
        LrUi.text(m, "Lives in: Mechanics › Efficiency row", Ui.BODY_S, LrUi.DIM, top = 6)
        LrUi.text(m, "Treadmill runs kept separate · speed only used inside this ratio", Ui.SMALL, LrUi.FAINT, top = 4)
        val mech = runCatching { Class.forName("dev.subt.trainingwidget.MechanicsActivity") }.getOrNull()
        if (mech != null) {
            LrUi.text(m, "Open Mechanics ›", Ui.BODY, LrUi.BLUE, top = 8)
            m.setOnClickListener { runCatching { startActivity(Intent(this, mech)) } }
        }
    }

    // ---------------------------------------------------------------- Fueling

    private fun fueling() {
        header("Fueling", "After runs ≥ 75 min, TTs and races")
        val runs = LongRunStore.runs(this)
        val cut = LocalDate.now().minusDays(3).toString()
        runs.lastOrNull { it.carbsPrompt && it.carbs == null && it.date >= cut && !LongRunStore.skipped(this, it.id) }?.let { r ->
            LrForm.build(this, LrUi.card(col), r, askCarbs = true, askStomach = true, askRpe = false) { render() }
        }

        val fed = runs.filter { it.carbsPrompt && it.gph != null }.takeLast(16)
        val c = LrUi.card(col)
        title(c, "Gut training · g/h on long runs")
        if (fed.isEmpty()) LrUi.text(c, "No carbs logged on long runs yet. Log them after your next long run to start.", Ui.BODY_S, LrUi.DIM, top = 6)
        else {
            chart(c, LrTrend(this, fed.map { pt(it, it.gph!!) }, LrUi.WARN, ref = 90.0, refLabel = "90") { "${it.roundToInt()} g/h" })
            val last = fed.last()
            val st = LongRunStore.stomach(this, last.id)
            val next = LongRunMath.nextGph(last.gph, st)
            if (next != null) {
                val step = st != null && st <= 3 && next > ((last.gph!! / 5).roundToInt() * 5)
                LrUi.text(c, if (step) "Next step: $next g/h next long run (+${LongRunMath.GPH_STEP})" else if (st == null) "Hold $next g/h next long run (add a stomach score to step up)" else "Hold $next g/h next long run (stomach $st)",
                    Ui.BODY_S, if (step) LrUi.GOOD else LrUi.WARN, top = 6)
            }
            val scores = fed.takeLast(6).map { LongRunStore.stomach(this, it.id)?.toString() ?: "–" }
            LrUi.text(c, "Stomach (last ${scores.size}): " + scores.joinToString(" · "), Ui.BODY_S, LrUi.DIM, top = 4)
        }
        LrUi.text(c, "Target 60–90 g/h for runs over 2 h", Ui.BODY_S, LrUi.DIM, top = 4)
        LrUi.text(c, "Under 75 min (SubT included) you don't need carbs during the run.", Ui.SMALL, LrUi.FAINT, top = 4)

        val w = LrUi.card(col)
        title(w, "Wattson fuel reminders")
        LrUi.text(w, "Every 25 min on long runs (planned 90 min or more) · waits for the book to go quiet", Ui.BODY_S, LrUi.DIM, top = 6)
        val row = LrUi.chipRow(w, top = 10)
        fun draw() {
            row.removeAllViews()
            val on = WattsonFuel.isOn(this)
            LrUi.addChip(row, LrUi.chip(this, "On", on) { WattsonFuel.setOn(this, true); draw() })
            LrUi.addChip(row, LrUi.chip(this, "Off", !on) { WattsonFuel.setOn(this, false); draw() })
        }
        draw()
    }

    // ---------------------------------------------------------------- Effort

    private fun effort() {
        header("Effort", "RPE from intervals.icu")
        val runs = LongRunStore.runs(this)
        val steadyRuns = runs.filter { LongRunMath.steady(it.name, it.secs, it.race, it.pctCp) && it.rpe != null }
        val fit = LongRunMath.fit(steadyRuns.map { it.pctCp!! * 100 to it.rpe!!.toDouble() })
        fun expectedText(r: LongRunStore.RunRow, felt: Int?): String? {
            val f = fit ?: return null
            val pc = r.pctCp ?: return null
            if (!LongRunMath.steady(r.name, r.secs, r.race, pc)) return null
            return "Expected for ${(pc * 100).roundToInt()}% CP: ${f.at(pc * 100).roundToInt().coerceIn(1, 10)}" + (felt?.let { " · felt $it" } ?: "")
        }

        val cut = LocalDate.now().minusDays(3).toString()
        runs.lastOrNull { it.rpe == null && it.date >= cut }?.let { r ->
            val c = LrUi.card(col)
            LrUi.text(c, "${LrUi.weekday(r.date)} ${Fmt.durSec(r.secs)} · ${r.name}", Ui.SMALL, LrUi.DIM)
            LrForm.build(this, c, r, askCarbs = false, askStomach = false, askRpe = true, expected = expectedText(r, null)) { render() }
        }

        val c = LrUi.card(col)
        title(c, "Felt vs usual at same power")
        if (fit == null) LrUi.text(c, "Needs 6 or more steady runs with RPE and power (not SubT, TT or race).", Ui.BODY_S, LrUi.DIM, top = 6)
        else {
            val res = steadyRuns.map { it to (it.rpe!! - fit.at(it.pctCp!! * 100)) }
            val shown = res.takeLast(16)
            chart(c, LrTrend(this, shown.map { pt(it.first, it.second) }, LrUi.BAD, ref = 0.0, refLabel = "usual") { "${LongRunMath.sgn1(it)} vs usual" })
            val streak = LongRunMath.harderStreak(res.map { it.second })
            val flag = LongRunMath.fatigueFlag(res.map { it.second })
            LrUi.text(c, when {
                flag -> "Felt harder $streak runs in a row → fatigue flag"
                streak > 0 -> "Last run felt harder than usual"
                else -> "Feeling about as usual for the power"
            }, Ui.BODY_S, if (flag) LrUi.BAD else LrUi.DIM, top = 6)
            Prefs.snapshot(this)?.days?.lastOrNull()?.let { day ->
                val form = day.shownForm
                val agree = if (!flag) "" else if (form <= -10) " agrees" else " doesn't show it: check sleep, heat or illness"
                LrUi.text(c, "Form (icu) ${FormCalc.fmt(form)}$agree", Ui.BODY_S, LrUi.DIM, top = 4)
            }
            val last = steadyRuns.last()
            expectedText(last, last.rpe)?.let { LrUi.text(c, "${LrUi.dayLabel(last.date)}: $it", Ui.SMALL, LrUi.WARN, top = 4) }
            LrUi.text(c, "Usual = your own RPE against power as % of CP (a straight-line fit over ${fit.n} steady runs).", Ui.SMALL, LrUi.FAINT, top = 4)
        }

        val s = LrUi.card(col)
        title(s, "Session RPE load (Foster)")
        val monday = LocalDate.now().with(DayOfWeek.MONDAY)
        fun week(from: LocalDate) = runs.filter { it.date >= from.toString() && it.date < from.plusDays(7).toString() }
        val thisW = week(monday); val lastW = week(monday.minusWeeks(1))
        fun srpe(l: List<LongRunStore.RunRow>) = l.mapNotNull { LongRunMath.sessionRpe(it.sessionRpe, it.rpe, it.secs) }.sum()
        fun load(l: List<LongRunStore.RunRow>) = l.mapNotNull { it.load }.sum()
        fun n(v: Double) = String.format(Locale.US, "%,d", v.roundToInt())
        LrUi.text(s, "This week ${n(srpe(thisW))} · last ${n(srpe(lastW))}", Ui.BODY, LrUi.TEXT, top = 6)
        LrUi.text(s, "intervals.icu load: this week ${load(thisW)} · last ${load(lastW)}", Ui.BODY_S, LrUi.DIM, top = 4)
        LrUi.text(s, "RPE × minutes (intervals.icu's session RPE when it has one), runs only, next to intervals.icu load", Ui.SMALL, LrUi.FAINT, top = 4)
    }

    // ---------------------------------------------------------------- the after-run prompt (from the notification)

    private fun logPage() {
        val id = runId
        val r = id?.let { i -> LongRunStore.runs(this).firstOrNull { it.id == i } }
        header("After your run", r?.let { "${LrUi.dayLabel(it.date)} · ${it.name}" } ?: "")
        if (r == null) { LrUi.text(LrUi.card(col), if (loading) "Reading the run from intervals.icu…" else "Run not found.", Ui.BODY_S, LrUi.DIM); return }
        val c = LrUi.card(col)
        val askCarbs = r.carbs == null
        val askRpe = r.rpe == null
        if (!askCarbs) LrUi.text(c, "intervals.icu already has carbs: ${r.carbs!!.roundToInt()} g" + (r.gph?.let { " · ${it.roundToInt()} g/h" } ?: ""), Ui.BODY_S, LrUi.DIM)
        if (!askRpe) LrUi.text(c, "intervals.icu already has RPE ${r.rpe}", Ui.BODY_S, LrUi.DIM, top = 2)
        LrForm.build(this, c, r, askCarbs = askCarbs, askStomach = r.carbsPrompt || r.isLong, askRpe = askRpe) { finish() }
        LrUi.text(col, "Open the workout ›", Ui.BODY, LrUi.BLUE, top = 4).setOnClickListener { WorkoutActivity.open(this, r.id, r.name) }
    }
}
