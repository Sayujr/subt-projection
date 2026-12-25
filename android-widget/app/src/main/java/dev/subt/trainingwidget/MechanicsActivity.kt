package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * More › Mechanics: Stryd-style visuals with our evidence-based scores. Tiles (CP, the Mechanics gauge, intervals.icu Form), the
 * 5-attribute radar and the Trends list, then the extra cards: fatigue signature, early warning, shoes, cadence vs stride, race
 * readiness (only in the 4 days before an A or B race), last run, gym link, Wattson's form cues, form power, hills, weight, a goal,
 * compare two runs, treadmill vs outdoor and the monthly report. Read only, except "Add to Tuesday" (a note on next Tuesday's gym session,
 * logged with Undo; never a new event, never a load change).
 * Every score is against your own last 90 days; a card without enough Stryd data says so instead of showing numbers.
 */
class MechanicsActivity : Activity() {
    companion object {
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, MechanicsActivity::class.java).apply { if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })

        private val RESEARCH = mapOf(
            MechMath.Attr.IMPACT to "Runners with past stress fractures land with a higher loading rate in lab studies (meta-analysis). Stryd's number is its own estimate, not a force plate, so it's a nudge, never an alarm.",
            MechMath.Attr.LANDING to "A 5–10% higher cadence lowers knee and hip load in lab studies. Compared at the same power, so pace and hills don't skew it.",
            MechMath.Attr.HOLD to "How much ground time, stiffness and duty factor drift from the first to the last 20% of a run, at the same power on flat ground. A fatigue marker, not a cue to chase. Lower drift is better.",
            MechMath.Attr.BOUNCE to "Less vertical oscillation goes with better running economy across studies (meta-analysis).",
            MechMath.Attr.SPRING to "Stiffer legs go with better economy in reviews; hops and plyometrics can raise it.",
            MechMath.Attr.EFFICIENCY to "Running effectiveness: speed (m/s) ÷ (power ÷ weight) on steady flat stretches in one power band; treadmill kept separate. Your trend only · research is mixed.",
        )
    }

    private lateinit var col: LinearLayout
    private lateinit var ui: GymUi
    private var data: MechStore.Data? = null
    private var status: String? = null
    private var statusView: TextView? = null
    private var loading = false
    private val openRows = HashSet<String>()
    private var cmpA: String? = null
    private var cmpB: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        openRows += MechStore.openRows(this)
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true; setBackgroundColor(MechColors.BLACK) }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col); setContentView(sv)
        render()
        sync(force = false)
    }

    // ---------------------------------------------------------------- loading

    private fun sync(force: Boolean) {
        if (loading) return
        // the first download is about 20 MB: on mobile data, ask once per session
        when (MechDataWarn.step(MechStore.firstLoad(this), MechDataWarn.onMobileData(this), MechDataWarn.choice, tapped = force)) {
            MechDataWarn.Step.GO -> {}
            MechDataWarn.Step.WAIT -> { status = MechDataWarn.WAITING; statusView?.text = status; return }
            MechDataWarn.Step.ASK -> {
                AlertDialog.Builder(this).setMessage(MechDataWarn.TEXT)
                    .setPositiveButton(MechDataWarn.NOW) { _, _ -> MechDataWarn.choice = true; sync(force) }
                    .setNegativeButton(MechDataWarn.WAIT) { _, _ ->
                        MechDataWarn.choice = false
                        status = MechDataWarn.WAITING; statusView?.text = status
                    }
                    .setCancelable(false).show()
                return
            }
        }
        val creds = Prefs.credentials(this)
        val app = applicationContext
        loading = true
        status = "Updating…"
        statusView?.text = status
        Thread {
            val cached = MechStore.load(app)
            runOnUiThread { if (cached != null) data = cached; if (!isFinishing) render() }
            val r = runCatching {
                if (creds == null) throw IllegalStateException("Connect intervals.icu in Settings.")
                MechStore.sync(app, creds, force) { msg -> runOnUiThread { status = msg; statusView?.text = msg } }
            }
            runOnUiThread {
                loading = false
                r.onSuccess { data = it; status = null }
                    .onFailure { status = (if (data != null) "Showing saved runs. " else "") + "Couldn't update: ${ErrText.plain(it)}"; DebugLog.error("mechanics: sync", it) }
                if (!isFinishing) render()
            }
        }.start()
    }

    // ---------------------------------------------------------------- building blocks

    private fun card(): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(MechColors.TILE); cornerRadius = ui.dp(16).toFloat() }
            setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(14))
        }
        col.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(10) })
        return c
    }

    private fun lp(hDp: Int, top: Int = 6) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(hDp)).apply { topMargin = ui.dp(top) }

    private fun needs(c: LinearLayout, what: String) = ui.text(c, "Needs Stryd data: $what.", 13f, GymColors.DIM, top = 6)

    private fun rowView(c: LinearLayout, left: String, right: String, color: Int = GymColors.TEXT, onClick: (() -> Unit)? = null) {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(6), 0, ui.dp(2)) }
        r.addView(TextView(this).apply { text = left; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(this).apply { text = right; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); gravity = Gravity.END })
        if (onClick != null) r.setOnClickListener { onClick() }
        c.addView(r)
    }

    private fun table(c: LinearLayout, head: List<String>, rows: List<List<Pair<String, Int>>>) {
        fun line(cells: List<Pair<String, Int>>, bold: Boolean) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(5), 0, ui.dp(1)) }
            cells.forEachIndexed { i, (t, color) ->
                r.addView(TextView(this).apply {
                    text = t; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, if (bold) 12f else 13.5f)
                    if (i > 0) gravity = Gravity.END
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, if (i == 0) 1.5f else 1f))
            }
            c.addView(r)
        }
        line(head.map { it to GymColors.FAINT }, true)
        rows.forEach { line(it, false) }
    }

    private fun day(d: LocalDate, p: String = "EEE d MMM") = d.format(DateTimeFormatter.ofPattern(p, Locale.US))
    private fun runLabel(r: MechMath.Run) = (r.day?.let { day(it) } ?: r.date) + " · " + r.name.take(28)
    private fun openRun(r: MechMath.Run) = WorkoutActivity.open(this, r.id, r.name)

    /** Opens one run, or lets you pick from a few (a week's or a month's runs on the weekly charts). */
    private fun openList(title: String, runs: List<MechMath.Run>) {
        val l = runs.sortedBy { it.date }
        when (l.size) {
            0 -> ui.toast("No runs in $title.")
            1 -> openRun(l[0])
            else -> AlertDialog.Builder(this).setTitle(title).setItems(l.map { runLabel(it) }.toTypedArray()) { _, i -> openRun(l[i]) }.setNegativeButton("Cancel", null).show()
        }
    }

    /** What tapping a weekly chart's label opens: that week's outdoor runs. */
    private fun weekOpen(all: List<MechMath.Run>, start: LocalDate): () -> Unit = { openList("Week of ${day(start, "d MMM")}", MechMath.between(all, start, start.plusDays(7))) }
    private fun f1(v: Double) = MechMath.fmt1(v)
    private fun f0(v: Double) = MechMath.fmt0(v)

    // ---------------------------------------------------------------- the page

    private fun render() {
        Scrubber.clearSticky()
        col.removeAllViews()
        val today = LocalDate.now()
        val all = data?.runs.orEmpty()
        val recent = MechMath.between(all, today.minusDays(MechMath.BASE_DAYS), today.plusDays(1))
        val p0 = MechMath.refPower(recent.filter { it.hasStryd }) ?: MechMath.refPower(recent)
        val pm = PowerModel.now(this)
        val kg = pm?.kg
        val u = MechMath.updateDay(today)
        val nRuns = MechMath.windowRuns(all, u)
        val sub = if (data == null) "Stryd metrics from intervals.icu" else "Your last $nRuns runs · updates in ${MechMath.daysToUpdate(today)} days"
        ui.header(col, "Mechanics", sub, debug = {
            "mechanics" to listOf("runs cached: ${all.size}", "with Stryd: ${all.count { it.hasStryd }}", "reference power: ${p0?.roundToInt() ?: "none"} W",
                "stream names: ${data?.streams ?: emptyMap<String, String>()}", "streams seen: ${data?.seen?.joinToString(",") ?: "none"}")
        })
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, ui.dp(8)) }
        statusView = TextView(this).apply { text = status ?: ""; textSize = 12.5f; setTextColor(GymColors.DIM) }
        top.addView(statusView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(TextView(this).apply { text = "⟳ Refresh"; textSize = 13f; setTextColor(GymColors.LINK); setOnClickListener { sync(force = true) } })
        col.addView(top)

        val scores: Map<MechMath.Attr, Double?> = if (p0 == null) emptyMap() else MechMath.Attr.entries.associateWith { MechMath.score(it, all, p0, kg, u) }
        tiles(pm, scores)
        if (p0 == null || all.count { it.hasStryd } < MechMath.MIN_RUNS) {
            val c = card()
            ui.text(c, if (data == null) (if (status == MechDataWarn.WAITING) "Waiting for Wi-Fi" else "Reading intervals.icu…") else "Needs Stryd data", 16f, GymColors.TEXT, bold = true)
            ui.text(c, "This page scores your running form from Stryd's streams (ground time, oscillation, leg spring stiffness, form power, impact) " +
                "on intervals.icu. It needs at least ${MechMath.MIN_RUNS} runs with them in the last 90 days" +
                (if (data != null) "; ${all.count { it.hasStryd }} found so far." else "."), 13.5f, GymColors.DIM, top = 4)
            return
        }
        readiness(all, p0, today)
        explainer()
        radar(scores)
        trends(all, p0, kg, today)
        // set 1
        fatigue(all, today)
        warnings(all, p0, today)
        shoes(all, p0)
        stride(MechMath.between(all, today.minusWeeks(12), today.plusDays(1)))
        // set 2
        lastRun(all, p0)
        gym(all, p0, today, scores[MechMath.Attr.SPRING])
        wattson()
        // form power
        formPower(all, p0, today)
        quadrant(all, p0, today)
        strides(all, p0, today)
        bestForm(all, p0, today)
        // sets 3 and 4
        hills(MechMath.between(all, today.minusWeeks(12), today.plusDays(1)))
        weight(all, p0, today)
        goal(all, p0, today)
        compare(all, p0, kg)
        treadmill(MechMath.between(all, today.minusDays(MechMath.BASE_DAYS), today.plusDays(1)), p0)
        monthly(all, p0, kg, today)
        ui.text(col, "Scored against your own last 90 days at about ${p0.roundToInt()} W (±5%), flat ground, outdoor. Only \"Add to Tuesday\" writes to intervals.icu (logged, with Undo).", 11.5f, GymColors.FAINT, top = 4)
    }

    // ---------------------------------------------------------------- base

    private fun tiles(pm: PowerModel.Now?, scores: Map<MechMath.Attr, Double?>) {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun tile(): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(MechColors.TILE); cornerRadius = ui.dp(14).toFloat() }
            setPadding(ui.dp(10), ui.dp(10), ui.dp(8), ui.dp(10))
        }
        fun lpT(end: Boolean) = LinearLayout.LayoutParams(0, ui.dp(116), 1f).apply { if (!end) marginEnd = ui.dp(8) }
        val cp = tile()
        ui.text(cp, "CP", 12.5f, GymColors.DIM)
        ui.text(cp, pm?.cp?.let { "${it.roundToInt()} W" } ?: "–", 24f, GymColors.TEXT, bold = true, top = 6)
        pm?.wkg?.let { ui.text(cp, String.format(Locale.US, "%.2f W/kg", it), 11.5f, GymColors.FAINT, top = 4) }
        r.addView(cp, lpT(false))
        val g = tile()
        ui.text(g, "Mechanics", 12.5f, GymColors.DIM)
        val (prot, perf) = MechMath.gauge(scores)
        g.addView(MechGauge(this, prot, perf), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        r.addView(g, lpT(false))
        val fm = tile()
        ui.text(fm, "Form (icu)", 12.5f, GymColors.DIM)
        val dayForm = Prefs.snapshot(this)?.days?.lastOrNull()
        val form = dayForm?.shownForm
        ui.text(fm, form?.let { FormCalc.fmt(it) } ?: "–", 24f, GymColors.TEXT, bold = true, top = 6)
        form?.let { ui.text(fm, FormZone.of(it).label.lowercase(Locale.US), 11.5f, GymColors.FAINT, top = 4) }
        r.addView(fm, lpT(true))
        col.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(10) })
    }

    private fun explainer() {
        val c = card()
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(MechColors.INNER); cornerRadius = ui.dp(12).toFloat() }
            setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
        }
        val h = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        h.addView(MechTagView(this, true, false))
        h.addView(TextView(this).apply { text = "Protect  ↔  "; textSize = 14f; setTextColor(GymColors.TEXT); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
        h.addView(MechTagView(this, false, true))
        h.addView(TextView(this).apply { text = "Perform"; textSize = 14f; setTextColor(GymColors.TEXT); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
        inner.addView(h)
        ui.text(inner, "Each attribute feeds Protect, Perform or both, from Impact on the protective end to Spring on the performance end. Scored vs your own 90 days.", 12.5f, GymColors.DIM, top = 4)
        c.addView(inner)
    }

    private fun radar(scores: Map<MechMath.Attr, Double?>) {
        val c = card()
        val attrs = MechMath.Attr.RADAR
        c.addView(MechRadar(this, attrs, attrs.map { scores[it] }), lp(300, 0))
        val gr = listOf(MechMath.Attr.SPRING, MechMath.Attr.BOUNCE, MechMath.Attr.LANDING, MechMath.Attr.IMPACT, MechMath.Attr.HOLD)
        ui.text(c, "research strength: " + gr.joinToString(" · ") { "${it.label} ${it.grade}" }, 11f, GymColors.FAINT, top = 4)
        ui.text(c, "How strong the studies behind each attribute are (A strongest). Not your score.", 10.5f, GymColors.FAINT, top = 1)
    }

    private fun raw(a: MechMath.Attr, p0: Double, kg: Double?): Triple<String, Int, (MechMath.Run) -> Double?> = when (a) {
        MechMath.Attr.IMPACT -> Triple("BW/s", 0) { r -> r.at(MechMath.M.ILR, p0) }
        MechMath.Attr.LANDING -> Triple("spm", 0) { r -> r.at(MechMath.M.CAD, p0) }
        MechMath.Attr.HOLD -> Triple("points", 1) { r -> r.dfDrift() }
        MechMath.Attr.BOUNCE -> Triple("cm", 1) { r -> r.at(MechMath.M.VO, p0) }
        MechMath.Attr.SPRING -> Triple("kN/m", 1) { r -> r.at(MechMath.M.LSS, p0) }
        MechMath.Attr.EFFICIENCY -> Triple("", 3) { r -> r.re(p0, kg) }
    }

    private fun trends(all: List<MechMath.Run>, p0: Double, kg: Double?, today: LocalDate) {
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(4), ui.dp(8), 0, ui.dp(8)) }
        head.addView(TextView(this).apply { text = "Trends"; textSize = 22f; setTextColor(GymColors.TEXT); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(TextView(this).apply { text = "● latest  ● previous  ▬ 8 weeks"; textSize = 11f; setTextColor(GymColors.DIM) })
        col.addView(head)
        for (a in MechMath.Attr.TRENDS) {
            val tr = MechMath.trend(a, all, p0, kg, today)
            val c = card()
            val h = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            h.addView(TextView(this).apply { text = a.label; textSize = 17f; setTextColor(GymColors.TEXT) })
            h.addView(MechTagView(this, a.protect, a.perform), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(6) })
            h.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            val lt = tr.latest; val pv = tr.previous
            if (lt != null && pv != null) {
                val dl = ((lt - pv) * 100).roundToInt()
                h.addView(TextView(this).apply { text = (if (dl >= 0) "↑" else "↓") + kotlin.math.abs(dl); textSize = 14f; setTextColor(if (dl >= 0) GymColors.GOOD else GymColors.BAD); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
            }
            val isOpen = a.name in openRows
            h.addView(TextView(this).apply { text = if (isOpen) "⌃" else "⌄"; textSize = 16f; setTextColor(GymColors.DIM); setPadding(ui.dp(14), 0, ui.dp(2), 0) })
            c.addView(h)
            h.setOnClickListener { if (!openRows.remove(a.name)) openRows += a.name; MechStore.setOpenRows(this, openRows); render() }
            if (lt == null && a == MechMath.Attr.IMPACT) {
                // when impact loading started recording, and how many runs it has of the 6 a score needs
                val since = all.filter { it.hasIlr && !it.treadmill }.mapNotNull { it.day }.minOrNull()
                val n = MechMath.between(all, MechMath.updateDay(today).minusDays(MechMath.BASE_DAYS), MechMath.updateDay(today)).count { it.at(MechMath.M.ILR, p0) != null }
                ui.text(c, MechNext.impactText(since, n), 13f, GymColors.DIM, top = 6)
            }
            else if (lt == null) needs(c, "too few runs with ${MechMath.parts(a).first().label.lowercase(Locale.US)} in the last 90 days")
            else c.addView(MechRangeBar(this, MechColors.of(a), tr), lp(76, 2))
            ui.text(c, "${a.source} · research strength ${a.grade}", 11.5f, GymColors.FAINT, top = 2)
            if (isOpen) rowDetail(c, a, all, p0, kg, today)
        }
    }

    private fun rowDetail(c: LinearLayout, a: MechMath.Attr, all: List<MechMath.Run>, p0: Double, kg: Double?, today: LocalDate) {
        val (unit, dec, f) = raw(a, p0, kg)
        if (a == MechMath.Attr.HOLD) {
            // duty factor drift per week, 8 weeks: a fatigue marker, lower is better
            val wk = MechMath.weeklyMeans(all, today, 8) { it.dfDrift() }
            val pts = wk.mapNotNull { (d, v) -> v?.let { MechLine.Pt(d, it, "Week of ${day(d, "d MMM")}", weekOpen(all, d)) } }
            ui.text(c, "DUTY FACTOR DRIFT · LAST 20% − FIRST 20%", 11f, GymColors.DIM, top = 10).letterSpacing = 0.06f
            if (pts.size >= 2) {
                c.addView(MechLine(this, pts, MechColors.of(a), "points", 1, zeroLine = true), lp(150))
                ui.text(c, "Latest week ${MechMath.signed1(pts.last().v)} points. Lower is better. A fatigue marker, not a cue to chase.", 12.5f, GymColors.TEXT, top = 4)
            } else needs(c, "runs of 40 min+ with ground time and cadence")
            val s = MechMath.slips(MechMath.between(all, today.minusWeeks(8), today.plusDays(1)))
            val bits = listOfNotNull(s.gctMs?.let { "ground time ${MechMath.signed0(it)} ms" }, s.lssPct?.let { "stiffness ${MechMath.signed1(it)}%" })
            if (bits.isNotEmpty()) ui.text(c, "Average drift, 8 weeks: " + bits.joinToString(" · ") + ".", 12.5f, GymColors.DIM, top = 2)
        } else {
            val pts = MechMath.series(MechMath.between(all, today.minusWeeks(8), today.plusDays(1)), f).map { (d, r, v) -> MechLine.Pt(d, v, r.name.take(30)) { openRun(r) } }
            if (pts.size >= 2) {
                val base = MechMath.series(MechMath.between(all, today.minusDays(90), today.plusDays(1)), f).map { it.third }.sorted()
                val band = if (base.size >= MechMath.MIN_RUNS) base[(base.size - 1) / 4] to base[(base.size - 1) * 3 / 4] else null
                ui.text(c, "EACH RUN AT ${p0.roundToInt()} W (±5%) · 8 WEEKS", 11f, GymColors.DIM, top = 10).letterSpacing = 0.06f
                c.addView(MechLine(this, pts, MechColors.of(a), unit, dec, band = band), lp(150))
                ui.text(c, "Latest ${String.format(Locale.US, "%.${dec}f", pts.last().v)} $unit".trim() + (band?.let { " · your middle half ${String.format(Locale.US, "%.${dec}f", it.first)}–${String.format(Locale.US, "%.${dec}f", it.second)}" } ?: ""), 12.5f, GymColors.TEXT, top = 4)
            }
            if (a == MechMath.Attr.EFFICIENCY) {
                val efRuns = MechMath.between(all, today.minusWeeks(8), today.plusDays(1)).filter { it.ef != null && !it.treadmill }
                efRuns.lastOrNull()?.let { r -> ui.text(c, "Efficiency factor (intervals.icu): ${String.format(Locale.US, "%.2f", r.ef!!)} on ${runLabel(r)}", 12.5f, GymColors.TEXT, top = 6) }
                val efPts = efRuns.mapNotNull { r -> r.day?.let { d -> MechLine.Pt(d, r.ef!!, r.name.take(30)) { openRun(r) } } }
                if (efPts.size >= 2) c.addView(MechLine(this, efPts, GymColors.GOOD, "EF", 2), lp(120))
            }
        }
        RESEARCH[a]?.let { ui.text(c, it, 12f, GymColors.FAINT, top = 6) }
    }

    // ---------------------------------------------------------------- set 1

    private fun fatigue(all: List<MechMath.Run>, today: LocalDate) {
        val c = card()
        ui.label(c, "Fatigue signature", "When your form starts to slip in steady long runs (75 min+; interval sessions, tests and races left out): ground time minute by minute on flat ground, adjusted for power so the line has no gaps. The slip point is the first minute after 20 where the next 10 minutes average 3%+ above minutes 10–20.")
        val long = MechNext.lastLong(MechMath.between(all, today.minusWeeks(12), today.plusDays(1)))
        val last = long.lastOrNull()
        if (last == null) { needs(c, "steady long runs with ground time"); return }
        ui.text(c, "Ground time vs minute · last ${long.size} long run${if (long.size == 1) "" else "s"}", 12.5f, GymColors.DIM, top = 4)
        val series = long.map { r -> MechOverlay.Series(r.gctMin, r.day?.let { day(it) } ?: r.date, r === last, r.slipMin) { openRun(r) } }
        c.addView(MechOverlay(this, series), lp(180))
        ui.text(c, "Power-adjusted: no gaps. Bold = latest.", 11.5f, GymColors.FAINT, top = 2)
        ui.text(c, "Latest · ${runLabel(last)}: " + (last.slipMin?.let { "ground time slips at $it min." } ?: "ground time held the whole run."), 13.5f, GymColors.TEXT, top = 4)
            .setOnClickListener { openRun(last) }
        // slip point by long run, the same runs (12 weeks)
        val slipRuns = MechMath.between(all, today.minusWeeks(12), today.plusDays(1)).filter { !it.treadmill && it.isLong && it.gctMin.size >= 60 && it.gctMin.count { v -> v != null } >= 45 }
        val pts = slipRuns.mapNotNull { r -> r.day?.let { d -> MechLine.Pt(d, (r.slipMin ?: r.gctMin.size).toDouble(), r.name.take(30) + if (r.slipMin == null) " · held" else "") { openRun(r) } } }
        if (pts.size >= 2) {
            ui.text(c, "SLIP POINT BY LONG RUN (MIN)", 11f, GymColors.DIM, top = 10).letterSpacing = 0.06f
            c.addView(MechLine(this, pts, GymColors.GOOD, "min", 0), lp(130))
            ui.text(c, "Interval sessions left out (only steady runs ≥75 min).", 11.5f, GymColors.FAINT, top = 2)
            val d = pts.last().v - pts.first().v
            ui.text(c, "${pts.first().v.roundToInt()} → ${pts.last().v.roundToInt()} min over ${pts.size} long runs" + (if (d >= 1) ": form holds longer." else if (d <= -1) ": slipping earlier." else "."), 13f, if (d >= 1) GymColors.GOOD else GymColors.TEXT, top = 4)
        }
        val s = MechMath.slips(long)
        if (s.n > 0) {
            ui.text(c, "WHAT SLIPS LATE (LAST ${long.size} RUNS)", 11f, GymColors.DIM, top = 10).letterSpacing = 0.06f
            s.gctMs?.let { rowView(c, "Ground time", "${MechMath.signed0(it)} ms", if (it > 3) GymColors.WARN else GymColors.DIM) }
            s.lssPct?.let { rowView(c, "Leg spring stiffness", "${MechMath.signed1(it)}%", if (it < -2) GymColors.WARN else GymColors.DIM) }
            s.cad?.let { rowView(c, "Cadence", "${MechMath.signed0(it)} spm", if (it < -2) GymColors.WARN else GymColors.DIM) }
            s.fpr?.let { rowView(c, "Form power ratio", "${MechMath.signed1(it)} points", if (it > 0.5) GymColors.WARN else GymColors.DIM) }
            s.df?.let { rowView(c, "Duty factor", "${MechMath.signed1(it)} points", if (it > 1) GymColors.WARN else GymColors.DIM) }
            ui.text(c, "First vs last 20% of ${s.n} long run${if (s.n == 1) "" else "s"}, at the same power.", 11.5f, GymColors.FAINT, top = 2)
        }
    }

    private fun warnings(all: List<MechMath.Run>, p0: Double, today: LocalDate) {
        val c = card()
        ui.label(c, "Early warning", "Gentle flags, never alarms. Last 14 days against the 6 weeks before, at the same power: impact up 5%+ together with stiffness down 3%+, or late-run duty factor drift up 1.5 points or more.")
        val w = MechMath.warnings(all, p0, today)
        if (w.isEmpty()) { ui.text(c, "Nothing to flag.", 13.5f, GymColors.GOOD, top = 4); return }
        for (f in w) {
            ui.text(c, f.title, 15f, GymColors.WARN, bold = true, top = 6)
            f.lines.forEach { ui.text(c, it, 13.5f, GymColors.TEXT, top = 2) }
        }
        ui.text(c, "Often comes before niggles. Ideas: an easy day instead of the next steady run, check your shoes, hops or calf raises in the next gym session.", 12.5f, GymColors.DIM, top = 6)
    }

    private fun shoes(all: List<MechMath.Run>, p0: Double) {
        val list = MechMath.shoes(all, p0, data?.gear.orEmpty(), data?.gearKm.orEmpty())
        val c = card()
        ui.label(c, "Shoes", "Shoes from intervals.icu gear (names from your gear list). Ground time and impact at the same power: each shoe's first 5 runs against its last 5.")
        fun more() = ui.text(c, "All shoes and miles ›", Ui.BODY, GymColors.LINK, top = 10).setOnClickListener { ShoesActivity.open(this) }
        if (list.isEmpty()) { ui.text(c, "No shoes on your runs in intervals.icu (or under 3 runs each).", 13f, GymColors.DIM, top = 4); more(); return }
        for (s in list.take(4)) {
            ui.text(c, s.name, 15f, GymColors.TEXT, bold = true, top = 8)
            ui.text(c, "${s.runs} runs" + (s.km?.let { " · ${MechMath.miKm(it)} in all" } ?: ""), 12.5f, GymColors.DIM)
            val dg = if (s.gctFirst != null && s.gctLast != null) s.gctLast - s.gctFirst else null
            val di = if (s.ilrFirst != null && s.ilrLast != null && s.ilrFirst > 0) (s.ilrLast / s.ilrFirst - 1) * 100 else null
            val parts = listOfNotNull(dg?.let { "ground time ${MechMath.signed0(it)} ms" }, di?.let { "impact ${MechMath.signed0(it)}%" })
            if (parts.isNotEmpty()) ui.text(c, parts.joinToString(" · ") + " vs its first runs", 13f, if ((dg ?: 0.0) >= 4 || (di ?: 0.0) >= 5) GymColors.BAD else GymColors.GOOD, top = 2)
            val pts = all.filter { !it.treadmill && it.gearId == s.id }.sortedBy { it.date }
                .mapNotNull { r -> val d = r.day ?: return@mapNotNull null; r.at(MechMath.M.GCT, p0)?.let { MechLine.Pt(d, it, "${s.name.take(22)} · ${r.name.take(22)}") { openRun(r) } } }
            if (pts.size >= 3) c.addView(MechLine(this, pts, GymColors.LINK, "ms", 0), lp(90, 4))
        }
        more()
    }

    private fun stride(runs: List<MechMath.Run>) {
        val c = card()
        ui.label(c, "Cadence vs stride", "How you go faster at each power level. Each dot is one run's flat time at one power level (40 W wide): cadence across, step length (speed ÷ steps a second) up. Last 12 weeks.")
        val cols = listOf(0xFF5A6E96.toInt(), GymColors.LINK, GymColors.GOOD, GymColors.WARN, MechColors.PK, GymColors.BAD)
        class P(val lv: Int, val cad: Double, val step: Double, val r: MechMath.Run)
        val raw = ArrayList<P>()
        for (r in runs.filter { !it.treadmill }) {
            val g = HashMap<Int, MechMath.Agg>()
            for ((k, a) in r.bins) { val lv = (MechMath.binMid(k) / 40).toInt(); g[lv] = (g[lv] ?: MechMath.Agg()).plus(a) }
            for ((lv, a) in g) {
                val cad = a.mean(MechMath.M.CAD, 120.0) ?: continue; val spd = a.mean(MechMath.M.SPD, 120.0) ?: continue
                raw += P(lv, cad, spd / (cad / 60.0), r)
            }
        }
        if (raw.size < MechMath.MIN_RUNS) { needs(c, "runs with cadence and speed"); return }
        val keys = raw.map { it.lv }.distinct().sorted()
        fun colOf(lv: Int) = cols[keys.indexOf(lv).coerceIn(0, cols.size - 1)]
        val dots = raw.map { q -> MechScatter.Dot(q.cad, q.step, colOf(q.lv), "${runLabel(q.r)} · ${q.lv * 40}–${q.lv * 40 + 40} W", { openRun(q.r) }) }
        c.addView(MechScatter(this, dots, "cadence", "step m", xDec = 0, yDec = 2), lp(220))
        ui.text(c, keys.joinToString("  ") { "● ${it * 40}–${it * 40 + 40} W" }, 11.5f, GymColors.DIM, top = 4)
        MechMath.strideText(MechMath.levels(runs)).forEachIndexed { i, t -> ui.text(c, t, 13.5f, if (i == 0) GymColors.TEXT else GymColors.GOOD, top = 4) }
    }

    // ---------------------------------------------------------------- set 2

    private fun readiness(all: List<MechMath.Run>, p0: Double, today: LocalDate) {
        val s = Prefs.snapshot(this) ?: return
        val race = MechMath.readinessRace(s.races.map { Triple(it.date, it.name, it.category) }, today) ?: return
        val c = card()
        val days = java.time.temporal.ChronoUnit.DAYS.between(today, race.first)
        ui.text(c, "Race readiness · ${race.second.take(24)} " + (if (days == 0L) "today" else "in $days day${if (days == 1L) "" else "s"}"), 16f, GymColors.LINK, bold = true)
        val base = MechMath.between(all, today.minusDays(90), today.plusDays(1))
        val week = MechMath.between(all, today.minusDays(7), today.plusDays(1))
        fun rank(f: (MechMath.Run) -> Double?, hb: Boolean): Double? {
            val pool = base.mapNotNull(f); val now = week.mapNotNull(f)
            if (pool.size < MechMath.MIN_RUNS || now.isEmpty()) return null
            return MechMath.percentile(now.average(), pool, hb)
        }
        fun txt(r: Double?) = r?.let { if (it >= 0.5) "top ${((1 - it) * 100).roundToInt().coerceAtLeast(1)}% of 90 days" else "bottom ${(it * 100).roundToInt().coerceAtLeast(1)}% of 90 days" } ?: "not enough data"
        fun col(r: Double?) = when { r == null -> GymColors.DIM; r >= 0.6 -> GymColors.GOOD; r >= 0.35 -> GymColors.DIM; else -> GymColors.WARN }
        val st = rank({ it.at(MechMath.M.LSS, p0) }, true); val im = rank({ it.at(MechMath.M.ILR, p0) }, false); val fp = rank({ it.fpr(p0) }, false)
        rowView(c, "Stiffness", txt(st), col(st)); rowView(c, "Impact", txt(im), col(im)); rowView(c, "Form power ratio", txt(fp), col(fp))
        val slip = base.lastOrNull { it.isLong && it.gctMin.size >= 60 }
        slip?.let { rowView(c, "Slip point (last long run)", it.slipMin?.let { m -> "$m min" } ?: "held the whole run", GymColors.DIM) }
        val sleep = s.days.takeLast(3).mapNotNull { it.sleepSecs }.takeIf { it.isNotEmpty() }?.average()?.div(3600)
        sleep?.let { rowView(c, "Sleep, last 3 nights", String.format(Locale.US, "%.1f h avg", it), if (it < 7) GymColors.WARN else GymColors.GOOD) }
        val fresh = (st ?: 0.5) >= 0.5 && (im ?: 0.5) >= 0.4
        ui.text(c, (if (fresh) "Legs look fresh. Keep the taper easy" else "Legs look a little flat: keep the last days short and easy") +
            (if (sleep != null && sleep < 7) "; sleep is the one thing to fix." else "."), 13.5f, GymColors.TEXT, top = 6)
        ui.text(c, "Shown only in the 4 days before A and B races. The last 7 days against your 90.", 11.5f, GymColors.FAINT, top = 2)
    }

    private fun lastRun(all: List<MechMath.Run>, p0: Double) {
        val r = all.lastOrNull { it.hasStryd && !it.treadmill } ?: return
        val c = card()
        ui.label(c, "Last run · form vs your 90 days", "Each bar is where this run ranks among your runs of the 90 days before it, at the same power (right = better). Also on the workout page.")
        ui.text(c, runLabel(r), 12.5f, GymColors.DIM, top = 2).setOnClickListener { openRun(r) }
        MechPostRun.fill(this, c, r, all, p0)
    }

    private fun gym(all: List<MechMath.Run>, p0: Double, today: LocalDate, spring: Double?) {
        val c = card()
        ui.label(c, "Gym link", "Weeks with 2+ strength sessions (from your intervals.icu activities) are marked pink; the line is leg spring stiffness at the same power, week by week. The numbers compare the change into the next week after gym weeks and after weeks without.")
        val gymDays = data?.gymDays.orEmpty().mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }
        val g = MechMath.gymLink(all, gymDays, p0, today)
        val pts = g.weeks.mapNotNull { (d, v) -> v?.let { MechLine.Pt(d, it, "Week of ${day(d, "d MMM")}" + if (d in g.gymWeeks) " · gym week" else "", weekOpen(all, d)) } }
        if (pts.size < 3) { needs(c, "leg spring stiffness on most weeks"); return }
        c.addView(MechLine(this, pts, GymColors.GOOD, "kN/m", 1, marks = g.gymWeeks), lp(150))
        ui.text(c, "pink = weeks with 2+ strength sessions", 11.5f, GymColors.FAINT, top = 2)
        if (g.afterGym != null && g.afterNone != null) {
            ui.text(c, "Stiffness ${signedKn(g.afterGym)} in weeks after them,", 13.5f, GymColors.TEXT, top = 4)
            ui.text(c, "${signedKn(g.afterNone)} after weeks without.", 13.5f, GymColors.DIM)
        } else ui.text(c, "Not enough gym and non-gym weeks yet to compare.", 13f, GymColors.DIM, top = 4)
        if (spring != null && spring < 0.3) {
            ui.text(c, "Stiffness is in your low 30% this fortnight. Ideas for the next gym day:", 13.5f, GymColors.TEXT, top = 8)
            PLYO.forEach { ui.text(c, "• $it", 13.5f, GymColors.TEXT, top = 2) }
            addToTuesday(c, (spring * 100).roundToInt(), today, data?.let { d -> today.toString() in d.gymDays })
        }
    }

    // ---------------------------------------------------------------- Add to Tuesday

    private val PLYO = listOf("Pogo hops  3×20", "Single-leg calf raises  3×12 each", "Low box jumps  3×6")
    private var tueMsg: String? = null
    private var tueBusy = false

    /**
     * "Add to Tuesday": appends the plyo ideas as a note to the description of next Tuesday's gym session in intervals.icu (logged with the old
     * description, Undo in Changes). Never creates an event, never changes load, never adds the note twice.
     */
    private fun addToTuesday(c: LinearLayout, springPct: Int, today: LocalDate, gymDoneToday: Boolean?) {
        // on a Tuesday whose gym session is already done (or past 14:00 when that can't be told), next Tuesday
        val tue = MechTuesday.target(today, java.time.LocalTime.now(), gymDoneToday)
        val tueTxt = day(tue)
        val rec = MechStore.tueRec(this, tue.toString())?.let { id -> FixLog.all(this).lastOrNull { it.id == id } }
        if (rec != null && !rec.undone) {
            ui.text(c, "Added to ${day(tue, "EEE d MMM")} · Gym", 14f, GymColors.GOOD, bold = true, top = 10)
            ui.text(c, "Undo", 13.5f, GymColors.LINK, top = 2).setOnClickListener { undoTuesday(rec, tue) }
            return
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        c.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) })
        ui.button(row, if (tueBusy) "Adding…" else "Add to Tuesday", primary = true, enabled = !tueBusy) { addTuesdayNow(tue, springPct) }
        ui.text(row, "  $tueTxt", 13f, GymColors.DIM)
        ui.text(c, "Adds a note to Tuesday's Gym workout in intervals.icu.", 12f, GymColors.DIM, top = 6)
        ui.text(c, "No new event · load unchanged · Undo in Changes.", 12f, GymColors.DIM, top = 1)
        tueMsg?.let { ui.text(c, it, 13f, GymColors.WARN, top = 6) }
    }

    private fun addTuesdayNow(tue: LocalDate, springPct: Int) {
        val creds = Prefs.credentials(this) ?: run { ui.toast("Connect intervals.icu first."); return }
        val ctx = applicationContext
        tueBusy = true; tueMsg = null; render()
        Thread {
            val r = runCatching {
                if (PreviewStore.active(ctx)) throw IllegalStateException(PreviewStore.NOTHING_SAVED)
                val ev = IcuApi(creds).fetchEventsRaw(tue, tue).firstOrNull {
                    MechNext.isGymEvent(it.optString("category"), it.optString("type"), it.optString("name"))
                } ?: return@runCatching "No gym workout on ${day(tue, "EEE d MMM")}"
                val id = ev.optLong("id")
                val api = GymIcu(creds)
                val cur = api.getEvent(id)
                val desc = if (cur.isNull("description")) null else cur.optString("description")
                if (MechNext.hasPlyoNote(desc)) return@runCatching "Already added to ${day(tue, "EEE d MMM")} · Gym"
                val body = org.json.JSONObject().put("description", MechNext.withPlyoNote(desc, MechNext.plyoNote(PLYO.map { it.replace("  ", " ") }, springPct)))
                val rec = IcuWriteLock.hold { FixWrite.event(ctx, api, id, tue.toString(), FixLog.Why.OTHER, "Mechanics: plyo ideas added to ${cur.optString("name").ifBlank { "Gym" }}", body) }
                MechStore.setTueRec(ctx, tue.toString(), rec.id)
                null
            }
            runOnUiThread {
                tueBusy = false
                r.onSuccess { tueMsg = it }.onFailure { tueMsg = "Not added: ${ErrText.shown("MechanicsActivity", it)}" }
                if (!isFinishing) render()
            }
        }.start()
    }

    private fun undoTuesday(rec: FixLog.Rec, tue: LocalDate) {
        val ctx = applicationContext
        Thread {
            val r = runCatching { IcuWriteLock.hold { FixLog.undo(ctx, rec) } }
            runOnUiThread {
                r.onSuccess { MechStore.setTueRec(ctx, tue.toString(), null); tueMsg = null; ui.toast("Put back") }
                    .onFailure { ui.toast("Undo failed: ${ErrText.shown("MechanicsActivity", it)}") }
                if (!isFinishing) render()
            }
        }.start()
    }

    private fun signedKn(v: Double) = (if (v >= 0) "+" else "−") + String.format(Locale.US, "%.1f", kotlin.math.abs(v)) + " kN/m"

    private fun wattson() {
        val c = card()
        ui.label(c, "Wattson · form cues")
        ui.text(c, "Wattson already speaks about form in work steps, at most once per rep (or per run), against your own first rep or first minutes, and never over your book:", 13f, GymColors.DIM, top = 4)
        listOf("Ground time +12 ms (chest or Stryd)" to "\"Quick feet\"", "Bounce +0.8 cm" to "\"Stay low and smooth\"", "Leg stiffness down 5%" to "\"Stay springy\"", "Form power +2 points" to "\"Run relaxed\"").forEach { (a, b) ->
            rowView(c, a, b, GymColors.GOOD)
        }
        ui.text(c, "Live form power can go on the live screen: Wattson settings › Live screen numbers › Form power (off by default, no extra speech). It shows a number once Wattson can read Stryd's form power live.", 12f, GymColors.FAINT, top = 6)
    }

    // ---------------------------------------------------------------- form power

    private fun formPower(all: List<MechMath.Run>, p0: Double, today: LocalDate) {
        val c = card()
        ui.label(c, "Form power, like for like", "Form power as a share of power, each run at the same power (±5% of ${p0.roundToInt()} W) on flat ground, outdoor. Lower = less power going into bouncing and braking. Grey band = your middle half of the 90 days.")
        val series = MechMath.series(MechMath.between(all, today.minusDays(90), today.plusDays(1))) { it.fpr(p0) }
        if (series.size < MechMath.MIN_RUNS) { needs(c, "form power"); return }
        val vals = series.map { it.third }.sorted()
        val band = vals[(vals.size - 1) / 4] to vals[(vals.size - 1) * 3 / 4]
        c.addView(MechLine(this, series.map { (d, r, v) -> MechLine.Pt(d, v, r.name.take(30)) { openRun(r) } }, MechColors.PK, "%", 1, band = band), lp(160))
        val recent = MechMath.meanOf(all, today.minusDays(14), today.plusDays(1)) { it.fpr(p0) }
        MechMath.wattsLost(recent, vals, p0)?.let { (best, _) ->
            val oldest = MechMath.weeklyMeans(all, today, 8) { it.fpr(p0) }.firstOrNull { it.second != null }?.let { it.first to it.second!! }
            val line = MechNext.formWattsText(recent!!, best, p0, oldest)
            ui.text(c, "WATTS LOST TO FORM", 11f, GymColors.DIM, top = 10).letterSpacing = 0.06f
            ui.text(c, "$line.", 13.5f, if (recent <= best) GymColors.GOOD else GymColors.TEXT, top = 2)
            ui.text(c, "Last 2 weeks ${f1(recent)}% at ${p0.roundToInt()} W · your best quarter ${f1(best)}%.", 12f, GymColors.DIM, top = 2)
        }
    }

    private fun quadrant(all: List<MechMath.Run>, p0: Double, today: LocalDate) {
        val c = card()
        ui.label(c, "Stiffness × form power", "Each run: leg spring stiffness across, form power ratio up, at the same power. Dashed lines are your own medians over 90 days; the big dot is the latest run.")
        val rs = MechMath.between(all, today.minusDays(90), today.plusDays(1)).mapNotNull { r -> val l = r.at(MechMath.M.LSS, p0) ?: return@mapNotNull null; r.fpr(p0)?.let { Triple(r, l, it) } }
        if (rs.size < MechMath.MIN_RUNS) { needs(c, "stiffness and form power"); return }
        val ml = MechMath.median(rs.map { it.second })!!; val mf = MechMath.median(rs.map { it.third })!!
        val last = rs.last()
        val dots = rs.map { (r, l, f) -> MechScatter.Dot(l, f, if (r === last.first) MechColors.PK else MechColors.PU, runLabel(r), { openRun(r) }, big = r === last.first) }
        c.addView(MechScatter(this, dots, "kN/m", "FP %", cross = ml to mf, xDec = 1, yDec = 1), lp(200))
        val q = MechMath.quad(last.second, last.third, ml, mf)
        ui.text(c, "Latest run: ${q.label}", 14f, GymColors.TEXT, bold = true, top = 4)
        ui.text(c, q.text, 13f, GymColors.DIM, top = 2)
        quadTrail(all, p0, today, ml, mf)
        quadMonths(all, p0, today)
    }

    private val QUAD_COL = mapOf(MechMath.Quad.STIFF_HIGH to 0xFF968CE6.toInt(), MechMath.Quad.SOFT_HIGH to MechColors.PU,
        MechMath.Quad.SOFT_LOW to 0xFFC85A96.toInt(), MechMath.Quad.STIFF_LOW to MechColors.PK)

    /** 8-week trail of weekly averages, joined, the latest big; the cross is your 90-day medians. */
    private fun quadTrail(all: List<MechMath.Run>, p0: Double, today: LocalDate, ml: Double, mf: Double) {
        val tr = MechNext.trail(all, p0, today)
        if (tr.size < 2) return
        val c = card()
        ui.label(c, "Stiffness × form power · 8-week trail", "Weekly averages at the same power: leg spring stiffness across, form power ratio up. Dashed lines are your 90-day medians; the big dot is this week.")
        val dots = tr.mapIndexed { i, (d, l, f) ->
            val latest = i == tr.size - 1
            MechScatter.Dot(l, f, if (latest) MechColors.PK else MechColors.PU, "Wk of ${day(d, "d MMM")} · ${f1(f)}%", weekOpen(all, d), big = latest)
        }
        c.addView(MechScatter(this, dots, "kN/m", "FP %", cross = ml to mf, xDec = 1, yDec = 1, trail = true,
            quads = listOf("Soft, costly", "Springy, costly", "Soft, smooth", "Springy, smooth")), lp(220))
        ui.text(c, "Lower form power ratio = smoother (down is good)", 12f, GymColors.DIM, top = 4)
        ui.text(c, "Scrub any dot · tap label → that week's runs", 11.5f, GymColors.FAINT, top = 1)
    }

    /** Runs per quadrant in each of the last 3 months (stacked), with a one-line takeaway. */
    private fun quadMonths(all: List<MechMath.Run>, p0: Double, today: LocalDate) {
        val from = today.withDayOfMonth(1).minusMonths(2)
        val rs = MechMath.between(all, from, today.plusDays(1)).mapNotNull { r -> val l = r.at(MechMath.M.LSS, p0) ?: return@mapNotNull null; r.fpr(p0)?.let { Triple(r, l, it) } }
        if (rs.size < MechMath.MIN_RUNS) return
        val ml = MechMath.median(rs.map { it.second })!!; val mf = MechMath.median(rs.map { it.third })!!
        val q = rs.mapNotNull { (r, l, f) -> r.day?.let { Triple(it, MechMath.quad(l, f, ml, mf), r) } }
        val months = MechNext.quadMonths(q.map { it.first to it.second }, today)
        val order = listOf(MechMath.Quad.STIFF_HIGH, MechMath.Quad.SOFT_HIGH, MechMath.Quad.SOFT_LOW, MechMath.Quad.STIFF_LOW)
        val c = card()
        ui.label(c, "Runs per quadrant by month", "Each run's quadrant against the medians of these 3 months, at the same power.")
        val rows = months.map { (ym, cnt) ->
            val tot = cnt.values.sum().coerceAtLeast(1)
            val mName = ym.month.getDisplayName(java.time.format.TextStyle.SHORT, Locale.US)
            MechStack.Row(mName, order.map { k ->
                val n = cnt[k] ?: 0
                MechStack.Seg(n.toDouble(), QUAD_COL[k]!!, "${MechNext.quadShort(k)} · $n run${if (n == 1) "" else "s"} (${n * 100 / tot}%)") {
                    openList("$mName · ${MechNext.quadShort(k)}", q.filter { java.time.YearMonth.from(it.first) == ym && it.second == k }.map { it.third })
                }
            })
        }
        c.addView(MechStack(this, rows), lp(120))
        ui.text(c, order.joinToString("  ") { "● " + MechNext.quadShort(it) }, 11f, GymColors.DIM, top = 4)
        MechNext.quadTakeaway(months)?.let { ui.text(c, it, 13f, GymColors.GOOD, top = 4) }
    }

    private fun strides(all: List<MechMath.Run>, p0: Double, today: LocalDate) {
        val c = card()
        ui.label(c, "Drills and strides", "Strides are counted only from marked steps of 30 s or less: in the planned workout paired with the run, or the run's intervals marked as work. Pink marks those weeks on the form power line.")
        val wk = MechMath.weeklyMeans(all, today, 10) { it.fpr(p0) }
        val weeks = wk.map { it.first }
        val sessions = weeks.associateWith { s -> MechMath.between(all, s, s.plusDays(7)).count { MechMath.isStrides(it) } }
        val marked = sessions.filterValues { it >= 1 }.keys
        ui.text(c, "Sessions per week: " + weeks.takeLast(8).joinToString("  ") { "${sessions[it] ?: 0}" } + "  (oldest → this week)", 13f, GymColors.TEXT, top = 4)
        val pts = wk.mapNotNull { (d, v) -> v?.let { MechLine.Pt(d, it, "Week of ${day(d, "d MMM")} · ${sessions[d] ?: 0} strides sessions", weekOpen(all, d)) } }
        if (pts.size >= 3) {
            c.addView(MechLine(this, pts, MechColors.PK, "% form power", 1, marks = marked), lp(140))
            val a = pts.filter { it.day in marked }.map { it.v }; val b = pts.filter { it.day !in marked }.map { it.v }
            if (a.isNotEmpty() && b.isNotEmpty()) ui.text(c, "Form power ratio ${f1(a.average())}% in strides weeks, ${f1(b.average())}% in others.", 13f, GymColors.DIM, top = 4)
        } else needs(c, "form power on most weeks")
        hillSprints(all, p0, today)
    }

    /** Runs with hill sprints (steps of about 45–90 s named or labelled "hill") against your other steady runs, at the same power. */
    private fun hillSprints(all: List<MechMath.Run>, p0: Double, today: LocalDate) {
        val rs = MechMath.between(all, today.minusDays(MechMath.BASE_DAYS), today.plusDays(1)).filter { it.hasStryd }
        val hill = rs.filter { MechMath.isHillSprints(it) }
        val normal = rs.filter { !MechMath.isHillSprints(it) && !it.structured && !MechMath.isStrides(it) }
        val c = card()
        ui.label(c, "Hill sprints vs normal runs", "Runs with hill sprints (steps of about 45–90 s named or labelled \"hill\" in the plan or the intervals) against your other steady runs, last 90 days. Form on the flat rest of each run at ${p0.roundToInt()} W (±5%).")
        if (hill.isEmpty()) { ui.text(c, "No runs with marked hill sprints in the last 90 days.", 13f, GymColors.DIM, top = 4); return }
        fun avg(l: List<MechMath.Run>, f: (MechMath.Run) -> Double?) = l.mapNotNull(f).takeIf { it.isNotEmpty() }?.average()
        val rows = listOf<Triple<String, (MechMath.Run) -> Double?, (Double) -> String>>(
            Triple("Stiffness", { it.at(MechMath.M.LSS, p0) }, { f1(it) }),
            Triple("Ground time", { it.at(MechMath.M.GCT, p0) }, { "${f0(it)} ms" }),
            Triple("Form power ratio", { it.fpr(p0) }, { "${f1(it)}%" }),
            Triple("Cadence", { it.at(MechMath.M.CAD, p0) }, { f0(it) }),
        ).mapNotNull { (label, f, fmt) ->
            val a = avg(normal, f); val b = avg(hill, f)
            if (a == null && b == null) null else listOf(label to GymColors.TEXT, (a?.let(fmt) ?: "–") to GymColors.TEXT, (b?.let(fmt) ?: "–") to GymColors.LINK)
        }
        if (rows.isEmpty()) { needs(c, "form data on the hill sprint runs"); return }
        table(c, listOf("", "Normal (${normal.size})", "Hill sprints (${hill.size})"), rows)
        hill.lastOrNull()?.let { r -> ui.text(c, "Latest: ${runLabel(r)} · ${r.hills} hill sprint${if (r.hills == 1) "" else "s"}", 12f, GymColors.DIM, top = 6).setOnClickListener { openRun(r) } }
    }

    private fun bestForm(all: List<MechMath.Run>, p0: Double, today: LocalDate) {
        val best = MechMath.bestForm(MechMath.between(all, today.minusDays(90), today.plusDays(1)), p0)
        val c = card()
        ui.label(c, "Best-form runs", "Your 5 runs of the 90 days with the lowest form power ratio at the same power. Tap one to open it.")
        if (best.size < 3) { needs(c, "form power"); return }
        best.forEach { (r, v) -> rowView(c, runLabel(r), "${f1(v)}%", MechColors.PK) { openRun(r) } }
    }

    // ---------------------------------------------------------------- sets 3 and 4

    private fun hills(runs: List<MechMath.Run>) {
        val h = MechMath.hills(runs)
        val c = card()
        ui.label(c, "Hills", "Ground time, impact and stiffness by slope, any power, last 12 weeks (slope from intervals.icu's grade, or altitude and distance).")
        val names = mapOf(-2 to "Down > 4%", -1 to "Down 1–4%", 0 to "Flat", 1 to "Up 1–4%", 2 to "Up > 4%")
        val rows = (-2..2).mapNotNull { k ->
            val a = h[k] ?: return@mapNotNull null
            if (a.time < 300) return@mapNotNull null
            listOf(names[k]!! to GymColors.TEXT, (a.mean(MechMath.M.GCT, 60.0)?.let { "${f0(it)} ms" } ?: "–") to GymColors.TEXT,
                (a.mean(MechMath.M.ILR, 60.0)?.let { f0(it) } ?: "–") to GymColors.TEXT, (a.mean(MechMath.M.LSS, 60.0)?.let { f1(it) } ?: "–") to GymColors.TEXT)
        }
        if (rows.size < 2) { needs(c, "runs with slope and ground time"); return }
        table(c, listOf("", "Ground time", "Impact", "Stiffness"), rows)
        val down = h[-2]?.mean(MechMath.M.ILR, 60.0); val flat = h[0]?.mean(MechMath.M.ILR, 60.0)
        if (down != null && flat != null && flat > 0 && down > flat * 1.05) {
            ui.text(c, "Steep downhills carry ${((down / flat - 1) * 100).roundToInt()}% more impact than flat.", 13.5f, GymColors.WARN, top = 6)
            ui.text(c, "Ideas: shorter steps downhill; flatter routes in the week before a race.", 12.5f, GymColors.DIM, top = 2)
        }
    }

    private fun weight(all: List<MechMath.Run>, p0: Double, today: LocalDate) {
        val w = data?.weights.orEmpty()
        val c = card()
        ui.label(c, "Weight vs form", "Body weight from intervals.icu wellness, week by week, against stiffness and impact at the same power. The change is the first 4 weeks against the last 4.")
        val weeks = 16
        val mon = MechMath.updateDay(today)
        val wk = (weeks - 1 downTo 0).map { k ->
            val s = mon.minusWeeks(k.toLong())
            val v = w.filterKeys { it >= s.toString() && it < s.plusDays(7).toString() }.values
            s to (if (v.isEmpty()) null else v.average())
        }
        val pts = wk.mapNotNull { (d, v) -> v?.let { MechLine.Pt(d, it, "Week of ${day(d, "d MMM")}", weekOpen(all, d)) } }
        if (pts.size < 4) { ui.text(c, "Needs weight logged in intervals.icu on most weeks.", 13f, GymColors.DIM, top = 4); return }
        c.addView(MechLine(this, pts, GymColors.DIM, "kg", 1), lp(120))
        val lss = MechMath.weeklyMeans(all, today, weeks) { it.at(MechMath.M.LSS, p0) }
        val ilr = MechMath.weeklyMeans(all, today, weeks) { it.at(MechMath.M.ILR, p0) }
        fun ends(l: List<Pair<LocalDate, Double?>>): Pair<Double, Double>? {
            val v = l.map { it.second }
            val a = v.take(4).filterNotNull(); val b = v.takeLast(4).filterNotNull()
            return if (a.isEmpty() || b.isEmpty()) null else a.average() to b.average()
        }
        val ew = ends(wk); val el = ends(lss); val ei = ends(ilr)
        if (ew != null) {
            val dk = ew.second - ew.first
            val parts = listOfNotNull(el?.let { "stiffness ${MechMath.signed0((it.second / it.first - 1) * 100)}%" }, ei?.let { "impact ${MechMath.signed0((it.second / it.first - 1) * 100)}%" })
            ui.text(c, "${MechMath.signed1(dk)} kg (${MechMath.signed1(dk * 2.20462)} lb)" + (if (parts.isNotEmpty()) ": " + parts.joinToString(", ") else "") + ".", 13.5f, GymColors.TEXT, top = 4)
        }
    }

    private fun goalNow(g: String, all: List<MechMath.Run>, p0: Double, today: LocalDate): Double? =
        MechMath.meanOf(all, today.minusDays(14), today.plusDays(1)) { MechMath.goalValue(g, it, p0) }

    private fun goal(all: List<MechMath.Run>, p0: Double, today: LocalDate) {
        val c = card()
        ui.label(c, "Goal", "One mechanics target at a time, measured at the same power (±5% of ${p0.roundToInt()} W) over your last 2 weeks of runs. On pace compares the weekly trend since you set it with the change a week still needed.")
        val g = MechStore.goal(this)
        if (g == null) {
            ui.text(c, "No goal set.", 13.5f, GymColors.DIM, top = 4)
            ui.button(c, "Set a goal") { pickGoal(all, p0, today) }
            return
        }
        val name = MechMath.GOAL_METRICS.firstOrNull { it.first == g.metric }?.second ?: g.metric
        ui.text(c, "$name: ${String.format(Locale.US, "%.2f", g.target)} by ${day(g.by, "d MMM")}", 15f, GymColors.TEXT, bold = true, top = 4)
        val now = goalNow(g.metric, all, p0, today)
        if (now == null) { needs(c, "recent runs with this metric"); }
        else {
            val pr = MechMath.goalProgress(g, now)
            c.addView(MechBar(this, pr, GymColors.GOOD), lp(16))
            ui.text(c, "${String.format(Locale.US, "%.2f", now)} now · started ${String.format(Locale.US, "%.2f", g.start)} · ${(pr * 100).roundToInt()}% of the way", 13f, GymColors.DIM, top = 2)
            val pts = MechMath.series(MechMath.between(all, g.startDate, today.plusDays(1))) { MechMath.goalValue(g.metric, it, p0) }.map { it.first to it.third }
            val on = MechMath.onPace(MechMath.slopePerWeek(pts), MechMath.neededPerWeek(g, now, today))
            on?.let { ui.text(c, if (it) "On pace: yes" else "On pace: not yet", 13f, if (it) GymColors.GOOD else GymColors.WARN, top = 2) }
        }
        ui.smallButtons(c, listOf(Triple("Change goal", false) { pickGoal(all, p0, today) }, Triple("End goal", false) { MechStore.setGoal(this, null); render() }))
    }

    private fun pickGoal(all: List<MechMath.Run>, p0: Double, today: LocalDate) {
        val items = MechMath.GOAL_METRICS
        AlertDialog.Builder(this).setTitle("Goal metric").setItems(items.map { it.second }.toTypedArray()) { _, which ->
            val m = items[which].first
            val now = goalNow(m, all, p0, today)
            if (now == null) { ui.toast("No recent runs with this metric yet."); return@setItems }
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0) }
            box.addView(TextView(this).apply { text = "Now ${String.format(Locale.US, "%.2f", now)}. Target:"; setTextColor(GymColors.DIM) })
            val et = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED; setText(String.format(Locale.US, "%.2f", now)) }
            box.addView(et)
            box.addView(TextView(this).apply { text = "Weeks to get there:"; setTextColor(GymColors.DIM) })
            val wk = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText("8") }
            box.addView(wk)
            AlertDialog.Builder(this).setTitle(items[which].second).setView(box)
                .setPositiveButton("Set") { _, _ ->
                    val t = et.text.toString().toDoubleOrNull()
                    val w = wk.text.toString().toLongOrNull()?.coerceIn(1, 52) ?: 8
                    if (t != null) { MechStore.setGoal(this, MechMath.Goal(m, now, t, today, today.plusWeeks(w))); render() }
                }.setNegativeButton("Cancel", null).show()
        }.setNegativeButton("Cancel", null).show()
    }

    private fun compare(all: List<MechMath.Run>, p0: Double, kg: Double?) {
        val rs = all.filter { it.hasStryd }.sortedByDescending { it.date }
        val c = card()
        ui.label(c, "Compare two runs", "Any two runs side by side, at the same power (±5% of ${p0.roundToInt()} W). Green = the better of the two.")
        if (rs.size < 2) { needs(c, "two runs"); return }
        val b = rs.firstOrNull { it.id == cmpB } ?: rs[0]
        val a = rs.firstOrNull { it.id == cmpA } ?: rs.firstOrNull { it.id != b.id && it.name.equals(b.name, true) } ?: rs[1]
        fun pick(onPick: (MechMath.Run) -> Unit) {
            val list = rs.take(80)
            AlertDialog.Builder(this).setTitle("Pick a run").setItems(list.map { runLabel(it) }.toTypedArray()) { _, i -> onPick(list[i]) }.setNegativeButton("Cancel", null).show()
        }
        ui.smallButtons(c, listOf(Triple("A: ${a.day?.let { day(it, "d MMM yy") } ?: a.date}", false) { pick { cmpA = it.id; render() } },
            Triple("B: ${b.day?.let { day(it, "d MMM yy") } ?: b.date}", false) { pick { cmpB = it.id; render() } }))
        ui.text(c, "A: ${a.name.take(34)}\nB: ${b.name.take(34)}", 12f, GymColors.DIM, top = 4)
        val rows = MechMath.compare(a, b, p0, kg)
        if (rows.isEmpty()) { ui.text(c, "Neither run has data at this power.", 13f, GymColors.DIM, top = 4); return }
        table(c, listOf("", "A", "B"), rows.map { r ->
            listOf(r.label to GymColors.TEXT, r.a to (if (r.better == -1) GymColors.GOOD else GymColors.DIM), r.b to (if (r.better == 1) GymColors.GOOD else GymColors.DIM))
        })
    }

    private fun treadmill(runs: List<MechMath.Run>, p0: Double) {
        val rows = MechMath.treadVsOut(runs, p0) ?: return
        val c = card()
        ui.label(c, "Treadmill vs outdoor", "The same power (±5% of ${p0.roundToInt()} W), last 90 days. Treadmill runs never mix into the outdoor scores.")
        table(c, listOf("", "Outdoor", "Treadmill"), rows.map { listOf(it.label to GymColors.TEXT, it.a to GymColors.TEXT, it.b to GymColors.LINK) })
    }

    private fun monthly(all: List<MechMath.Run>, p0: Double, kg: Double?, today: LocalDate) {
        val lines = MechMath.monthly(all, p0, kg, today) ?: return
        val month = today.withDayOfMonth(1).minusMonths(1).format(DateTimeFormatter.ofPattern("MMMM", Locale.US))
        val c = card()
        ui.text(c, "$month form report", 16f, GymColors.LINK, bold = true)
        lines.forEach { (a, b) -> rowView(c, a, b) }
        ui.text(c, "Ready on the 1st of each month.", 11.5f, GymColors.FAINT, top = 4)
        ui.button(c, "Share") {
            val text = "$month form report\n" + lines.joinToString("\n") { "${it.first}: ${it.second}" }
            runCatching { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share report")) }
        }
    }
}
