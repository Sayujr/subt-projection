package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * "Plan ahead": compare ways out of a dip on one graph, build a scenario from your tools, and (only after you confirm) put it
 * in intervals.icu, with Undo. The maths is [Planner]; reading and writing is [PlannerFlow].
 */
class PlannerActivity : Activity() {
    companion object {
        const val EXTRA_MODE = "mode"
        fun open(ctx: Context, how: String? = null) {
            ctx.startActivity(Intent(ctx, PlannerActivity::class.java).apply { if (how != null) putExtra(EXTRA_MODE, how); if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        }

        private val TOOL_COLOR = mapOf(
            Planner.Tool.SUNDAY to 0xFFE24D8B.toInt(), Planner.Tool.MIDWEEK to 0xFFD28E05.toInt(), Planner.Tool.EASY_LONG to 0xFF338CED.toInt(),
            Planner.Tool.DOUBLE to 0xFF338CED.toInt(), Planner.Tool.BIKE to 0xFFE76624.toInt(), Planner.Tool.BIKE_WEEKEND to 0xFFE76624.toInt(),
            Planner.Tool.WALKS to 0xFF00A888.toInt(), Planner.Tool.XFACTOR to 0xFF9085E9.toInt())
        private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    }

    private enum class Mode { COMPARE, BUILD, REVIEW, SOLVE }

    private lateinit var ui: GymUi
    private lateinit var col: LinearLayout
    private var mode = Mode.COMPARE
    private var data: Planner.Data? = null
    private var dip: Planner.Dip? = null
    private var scenarios = ArrayList<Planner.Scenario>()
    private var picked = ArrayList<String>()
    private var bold: String? = null
    private var editing: Planner.Scenario? = null
    private var busy = false
    private var loading = false
    private var status: String? = null
    /** Ticks you changed on the review page, by [Planner.key]; the rest follow [ticked]. */
    private val ticks = HashMap<String, Boolean>()
    /** Weeks (their Monday) folded open or shut by you on the review page. */
    private val folds = HashMap<LocalDate, Boolean>()
    /** The week picked on the weekly chart (its Sunday). */
    private var weekPick: LocalDate? = null
    private var limitsOpen = false
    // "Get back by a date"
    private var goal: PlannerSolve.Goal? = null
    private var by: LocalDate? = null
    private var number: Double? = null
    private var solveTools: Set<Planner.Tool>? = null
    private var answer: PlannerSolve.Answer? = null
    private var asked: PlannerSolve.Ask? = null
    private var shownWay = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col)
        setContentView(sv)
        data = PlannerStore.data(this)
        setUp()
        when (intent?.getStringExtra(EXTRA_MODE)) {
            "build" -> { editing = scenarios.firstOrNull(); if (editing != null) mode = Mode.BUILD }
            "solve" -> mode = Mode.SOLVE
            XFactorCard.MODE_BUILD, XFactorCard.MODE_REVIEW -> xWanted = intent.getStringExtra(EXTRA_MODE)
            "review" -> { editing = scenarios.firstOrNull(); if (editing != null) mode = Mode.REVIEW }
        }
        // the phone was turned (or the page was rebuilt): the same screen, with your edits
        savedInstanceState?.getString("editing")?.let { j ->
            runCatching { editing = PlannerStore.scenario(org.json.JSONObject(j)); mode = Mode.valueOf(savedInstanceState.getString("mode")!!) }.onFailure { editing = null; mode = Mode.COMPARE }
        }
        savedInstanceState?.getString("ticks")?.let { j -> runCatching { val o = org.json.JSONObject(j); for (k in o.keys()) ticks[k] = o.getBoolean(k) } }
        savedInstanceState?.getStringArrayList("solve")?.let { l -> runCatching {
            goal = PlannerSolve.Goal.valueOf(l[0]); by = LocalDate.parse(l[1]); number = l[2].toDoubleOrNull(); solveTools = l.drop(3).mapNotNull { Planner.Tool.of(it) }.toSet(); mode = Mode.SOLVE
        } }
        if (savedInstanceState != null) xWanted = null
        openX(!XFactorCard.stale(data))
        render()
        reload()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        editing?.let { out.putString("editing", PlannerStore.toJson(it).toString()); out.putString("mode", mode.name) }
        if (ticks.isNotEmpty()) out.putString("ticks", org.json.JSONObject(ticks as Map<*, *>).toString())
        val g = goal; val b = by
        if (mode == Mode.SOLVE && g != null && b != null) out.putStringArrayList("solve", ArrayList(listOf(g.name, b.toString(), number.toString()) + solveTools.orEmpty().map { it.key }))
    }

    /** Keeps the edits on the phone until they are saved or discarded; edits that end where they began are no draft. */
    private fun keepDraft() {
        val e = editing ?: return
        val saved = scenarios.firstOrNull { it.id == e.id }
        if (e == saved || (saved == null && e.on.isEmpty())) PlannerStore.dropDraft(this, e.id) else PlannerStore.saveDraft(this, e)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when (mode) {
            Mode.REVIEW -> { mode = Mode.BUILD; render() }
            Mode.BUILD -> { mode = Mode.COMPARE; editing = null; render() }
            Mode.SOLVE -> { mode = Mode.COMPARE; render() }
            Mode.COMPARE -> super.onBackPressed()
        }
    }

    /** Opened from the Fitness page's faster-session card: its scenario, on the tools or on the review page with only the first swap ticked. */
    private var xWanted: String? = null
    private fun openX(ready: Boolean) {
        val how = xWanted ?: return
        val d = data ?: return
        if (!ready) return
        xWanted = null
        val s = (PlannerStore.drafts(this) + scenarios).firstOrNull { it.id == XFactorCard.SCENARIO } ?: XFactorCard.scenario(d)
        editing = s; mode = Mode.BUILD
        if (how == XFactorCard.MODE_REVIEW) {
            val w = Planner.changes(d, s).filter { it.writes }.sortedBy { it.date }
            if (w.isNotEmpty()) { mode = Mode.REVIEW; w.forEachIndexed { i, c -> ticks[Planner.key(c)] = i == 0 } }
        }
    }

    private fun trip(): Pair<LocalDate?, LocalDate?> = runCatching { TravelStore.trip(this)?.let { it.start to it.end } }.getOrNull() ?: (null to null)

    /** Scenarios, ticks and the dip for the data in hand. */
    private fun setUp() {
        val (ts, te) = trip()
        val d = (data ?: return).startingAfter(te).also { data = it }
        dip = Planner.dip(d, ts, te)
        scenarios = ArrayList(PlannerStore.scenarios(this) ?: Planner.starters(d))
        picked = ArrayList(PlannerStore.picked(this).filter { id -> scenarios.any { it.id == id } })
        if (picked.isEmpty() && PlannerStore.scenarios(this) == null) picked = ArrayList(scenarios.take(2).map { it.id })
    }

    private fun reload() {
        if (loading) return
        loading = true
        Thread {
            val r = runCatching { PlannerFlow.fetch(applicationContext) }
            runOnUiThread {
                loading = false
                r.onSuccess { data = it; setUp(); openX(true) }.onFailure { e -> if (data == null) status = "Couldn't read intervals.icu: ${ErrText.shown("PlannerActivity", e)}" }
                if (!isFinishing) render()
            }
        }.start()
    }

    // ---------------------------------------------------------------- pieces

    private fun xDays(r: Planner.Result) = r.writes.filter { it.tool == Planner.Tool.XFACTOR }.map { it.date }
    private fun f1(v: Double) = String.format(Locale.US, "%.1f", v)
    private fun day(d: LocalDate?) = d?.format(DAY)

    private fun summary(r: Planner.Result, minutes: Int): String = listOfNotNull(
        dip?.let { if (r.back != null) "Back ${day(r.back)}" else "Not back by ${day(r.series.dates.last())}" },
        dip?.let { if (r.level != null) "level ${day(r.level)}" else "never level" },
        r.lowestForm?.let { "Form ${FormCalc.fmt(it)}" },
        "${Planner.dur(minutes)} a week",
    ).joinToString(" · ")

    private fun chart(parent: LinearLayout, d: Planner.Data, plan: Planner.Series, lines: List<PlannerChart.Line>, boldAt: Int?, until: LocalDate) {
        val w = resources.displayMetrics.widthPixels - ui.dp(52)
        val bmp = PlannerChart.render(d, dip, plan, lines, boldAt, until, w, ui.dp(210), ui.d)
        val iv = ImageView(this).apply { setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_XY }
        parent.addView(iv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, bmp.height).apply { topMargin = ui.dp(6) })
        ChartHits.get(bmp)?.let { Scrub.attach(iv, bmp, it) }
        ui.text(parent, (if (dip != null) "━ no dip (white)   " else "") + "┅ your plan   ━ scenarios · drag to read a day", 11.5f, GymColors.FAINT, top = 4)
    }

    private fun stepper(parent: LinearLayout, label: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit) {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(6), 0, 0) }
        r.addView(TextView(this).apply { text = label; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); setTextColor(GymColors.DIM) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        fun btn(t: String, f: () -> Unit) = TextView(this).apply {
            text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); setTextColor(GymColors.TEXT); setPadding(ui.dp(14), ui.dp(3), ui.dp(14), ui.dp(3))
            setBackgroundResource(R.drawable.input_bg); contentDescription = if (t == "+") "More: $label" else "Less: $label"; setOnClickListener { f() }
        }
        r.addView(btn("−", onMinus))
        r.addView(TextView(this).apply { text = value; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTextColor(GymColors.TEXT); minWidth = ui.dp(96); gravity = Gravity.CENTER })
        r.addView(btn("+", onPlus))
        parent.addView(r)
    }

    private fun render() {
        col.removeAllViews()
        val d = data
        if (d == null) {
            ui.header(col, "Plan ahead", "")
            val c = ui.card(col)
            ui.text(c, if (loading) "Reading intervals.icu…" else (status ?: "Connect intervals.icu to plan ahead."), 14.5f, GymColors.DIM)
            if (!loading) ui.button(c, "Try again") { reload(); render() }
            return
        }
        when (mode) { Mode.COMPARE -> compare(d); Mode.BUILD -> build(d); Mode.REVIEW -> review(d); Mode.SOLVE -> solve(d) }
    }

    // ---------------------------------------------------------------- 1. compare

    private fun compare(d: Planner.Data) {
        val base = Planner.result(d, null, dip)
        val yesterday = d.today.minusDays(1)
        val gap = dip?.let { dp -> d.byDate[yesterday]?.let { dp.gapOn(yesterday, it.ctl) } }
        ui.header(col, "Plan ahead", when {
            gap != null && gap > 0.05 -> "Fitness is ${f1(gap)} under where it would be without the dip"
            dip != null -> "Fitness is level with where it would be without the dip"
            else -> "No dip found · scenarios are set against your plan"
        })
        if (base == null) { ui.text(ui.card(col), "Not enough Fitness history from intervals.icu yet.", 14f, GymColors.DIM); return }
        val results = scenarios.associate { it.id to Planner.result(d, it, dip) }
        val shown = picked.mapNotNull { id -> scenarios.firstOrNull { it.id == id } }.take(Planner.MAX_PICKED)
        val lines = shown.mapIndexedNotNull { i, s -> results[s.id]?.let { PlannerChart.Line(s.name, PlannerChart.SLOTS[i], it.series, xDays(it)) } }
        val until = (shown.mapNotNull { results[it.id]?.horizon } + d.today.plusWeeks(8)).max()
        val c = ui.card(col)
        ui.label(c, "Fitness", "White is Fitness had the dip not happened: every day from the dip on gets your usual load for that weekday before it (the higher of your last two or four weeks, and never less than what holds Fitness level). " +
            "Grey dashed is your plan as it stands in intervals.icu. A coloured line is a ticked scenario: intervals.icu's own loads, with each tool's change added and Fitness (42 days) and Fatigue (7 days) played forward. " +
            "Back is the first day Fitness is where it was before the dip. Level is the first day within ${Planner.LEVEL_WITHIN} of the white line.")
        chart(c, d, base.series, lines, bold?.let { b -> shown.indexOfFirst { it.id == b }.takeIf { it >= 0 } }, until)

        val planMin = Planner.plannedMinutesPerWeek(d, 8)
        val lim = PlannerStore.limits(this)
        fun over(r: Planner.Result, to: LocalDate) = Planner.weeks(d, r.series, r.changes, lim, to).count { it.over }.let { if (it > 0) " · ⚠ $it ${if (it == 1) "week" else "weeks"} over your limit" else "" }
        val pc = ui.card(col)
        row(pc, PlannerChart.PLAN, "Current plan", summary(base, planMin) + over(base, until), ticked = null, isBold = false, onTick = null, onName = { bold = null; render() }, onEdit = null)
        val drafts = PlannerStore.drafts(this)
        for (s in scenarios) {
            val r = results[s.id] ?: continue
            val slot = shown.indexOf(s)
            row(pc, if (slot >= 0) PlannerChart.SLOTS[slot] else GymColors.FAINT, s.name,
                summary(r, Planner.plannedMinutesPerWeek(d, s.weeks) + r.minutes.values.sum()) + (if (r.estimate) " · est." else "") + over(r, r.horizon) + (if (drafts.any { it.id == s.id }) " · unsaved edits: tap Edit" else ""),
                ticked = slot >= 0, isBold = bold == s.id,
                onTick = {
                    if (s.id in picked) { picked.remove(s.id); if (bold == s.id) bold = null }
                    else if (picked.size >= Planner.MAX_PICKED) ui.toast("Up to ${Planner.MAX_PICKED} at once: untick one first")
                    else picked.add(s.id)
                    PlannerStore.setPicked(this, picked); render()
                },
                onName = { if (s.id in picked) { bold = if (bold == s.id) null else s.id; render() } },
                onEdit = { editing = drafts.firstOrNull { it.id == s.id } ?: s; mode = Mode.BUILD; render() })
        }
        for (s in drafts.filter { x -> scenarios.none { it.id == x.id } }) row(pc, GymColors.FAINT, s.name, "Not saved yet", ticked = null, isBold = false, onTick = null,
            onName = { editing = s; mode = Mode.BUILD; render() }, onEdit = { editing = s; mode = Mode.BUILD; render() })
        ui.button(pc, "+ New scenario") {
            editing = Planner.Scenario("s" + System.currentTimeMillis(), "Scenario ${scenarios.size + 1}")
            mode = Mode.BUILD; render()
        }
        ui.button(pc, "Get back by a date ›") { mode = Mode.SOLVE; render() }
        val b = bold?.let { results[it] }
        weekCard(d, b ?: base, b?.scenario?.name ?: "Current plan", b?.horizon ?: until, if (b != null) ({ s -> editing = b.scenario; openReview(s) }) else null)
        undoCard()
        if (loading) ui.text(col, "Reading intervals.icu…", 12f, GymColors.FAINT, top = 2)
    }

    private fun row(parent: LinearLayout, color: Int, name: String, sub: String, ticked: Boolean?, isBold: Boolean, onTick: (() -> Unit)?, onName: () -> Unit, onEdit: (() -> Unit)?) {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(8), 0, ui.dp(6)) }
        r.addView(TextView(this).apply {
            text = when (ticked) { true -> "☑"; false -> "☐"; else -> "●" }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (ticked == null) 14f else 22f); setTextColor(color); setPadding(0, 0, ui.dp(12), 0); minWidth = ui.dp(34); gravity = Gravity.CENTER
            if (onTick != null) { contentDescription = (if (ticked == true) "Hide " else "Show ") + name; setOnClickListener { onTick() } }
        })
        val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setOnClickListener { onName() } }
        t.addView(TextView(this).apply { text = name; setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f); setTextColor(GymColors.TEXT); typeface = Typeface.create(if (isBold) "sans-serif-black" else "sans-serif-medium", Typeface.NORMAL) })
        t.addView(TextView(this).apply { text = sub; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); setTextColor(GymColors.DIM) })
        r.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (onEdit != null) r.addView(TextView(this).apply { text = "Edit ›"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); setTextColor(GymColors.LINK); setPadding(ui.dp(10), ui.dp(8), 0, ui.dp(8)); setOnClickListener { onEdit() } })
        parent.addView(r)
    }

    private fun undoCard() {
        val rec = PlannerFlow.pending(this) ?: return
        val c = ui.card(col)
        ui.text(c, "Applied ${if (rec.day == LocalDate.now().toString()) "today" else rec.day}: ${rec.label}", 14f, GymColors.GOOD)
        ui.text(c, "${rec.changed} changed, ${rec.added} added in intervals.icu.", 12.5f, GymColors.DIM, top = 2)
        status?.let { ui.text(c, it, 12.5f, GymColors.DIM, top = 4) }
        ui.button(c, "Undo", enabled = !busy) { runWrite("Undoing…", "Couldn't undo") { PlannerFlow.undo(applicationContext) } }
    }

    // ---------------------------------------------------------------- 2. the toolkit

    /** [s] is the scenario with one setting changed; the name is the one in the box now, which may have been typed since. */
    private fun set(s: Planner.Scenario) { editing = s.copy(name = editing?.name ?: s.name); keepDraft(); render() }

    private fun build(d: Planner.Data) {
        val s = editing ?: return
        val r = Planner.result(d, s, dip)
        val base = Planner.result(d, null, dip)
        ui.header(col, "Build a scenario", if (r != null) summary(r, Planner.plannedMinutesPerWeek(d, s.weeks) + r.minutes.values.sum()) else "", onBack = { mode = Mode.COMPARE; editing = null; render() })
        if (r == null || base == null) return

        val nc = ui.card(col)
        ui.label(nc, "Name")
        nc.addView(EditText(this).apply {
            setText(s.name); setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); setSingleLine(); setBackgroundResource(R.drawable.input_bg)
            setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8))
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(e: Editable?) { editing = editing?.copy(name = e?.toString()?.trim().orEmpty().ifEmpty { "Scenario" }); keepDraft() }
                override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(6) })

        val cc = ui.card(col)
        val total = r.shares.values.sum()
        ui.label(cc, "Switched on", "Each tool's number is what it adds to Fitness by ${day(r.horizon)} by itself; they add up to the whole change. \"est.\" marks a load the app scaled from your own workouts; a library workout uses intervals.icu's load as it is.",
            right = "${Planner.signed1(total)} by ${day(r.horizon)}", rightColor = GymColors.TEXT)
        chart(cc, d, base.series, listOf(PlannerChart.Line(s.name, PlannerChart.SLOTS[0], r.series, xDays(r))), null, r.horizon)
        val parts = Planner.Tool.values().filter { (r.shares[it] ?: 0.0) > 0.0 }
        if (parts.isNotEmpty()) cc.addView(BandViews.stripView(this, parts.map { r.shares[it]!! }, parts.map { TOOL_COLOR[it]!! }, resources.displayMetrics.widthPixels - ui.dp(52)))

        weekCard(d, r, null, r.horizon, if (r.writes.isNotEmpty()) ({ w -> save(); openReview(w) }) else null)

        val tc = ui.card(col)
        ui.label(tc, "Your tools")
        val runs = d.lib.filter { it.type.contains("Run", true) }
        for (t in Planner.Tool.values()) {
            val on = t in s.on
            val share = r.shares[t]; val mins = r.minutes[t]
            val est = r.changes.any { it.tool == t && it.estimate }
            val value = if (!on) "" else if (r.changes.none { it.tool == t }) "nothing to change" else
                Planner.signed1(share ?: 0.0) + (if (est) " est." else "") + (mins?.takeIf { it != 0 }?.let { " · ${if (it > 0) "+" else "−"}${Planner.dur(Math.abs(it))} a week" } ?: "")
            toolRow(tc, t, on, sub(t, s), value) { v -> if (v && t == Planner.Tool.XFACTOR && s.xWork.isEmpty()) set(s.copy(on = s.on + t, xWork = listOfNotNull(XFactor.usual(d.lib)))) else set(s.copy(on = if (v) s.on + t else s.on - t)) }
            if (on) when (t) {
                Planner.Tool.SUNDAY -> pick(tc, "Sunday workouts, in turn", s.sunday, runs.filter { it.seconds >= 75 * 60 }) { set(s.copy(sunday = it)) }
                Planner.Tool.MIDWEEK -> pick(tc, "Wednesday workouts, in turn", s.midweek, runs.filter { it.seconds >= 45 * 60 }) { set(s.copy(midweek = it)) }
                Planner.Tool.EASY_LONG -> {
                    stepper(tc, "Length", "${s.easyTo} min", { set(s.copy(easyTo = (s.easyTo - 15).coerceAtLeast(45))) }, { set(s.copy(easyTo = (s.easyTo + 15).coerceAtMost(150))) })
                    stepper(tc, "How often", if (s.easyEvery == 1) "every week" else "every ${s.easyEvery} weeks", { set(s.copy(easyEvery = (s.easyEvery - 1).coerceAtLeast(1))) }, { set(s.copy(easyEvery = (s.easyEvery + 1).coerceAtMost(4))) })
                }
                Planner.Tool.DOUBLE -> {
                    stepper(tc, "Length", "${s.doubleMin} min", { set(s.copy(doubleMin = (s.doubleMin - 10).coerceAtLeast(20))) }, { set(s.copy(doubleMin = (s.doubleMin + 10).coerceAtMost(60))) })
                }
                Planner.Tool.BIKE -> stepper(tc, "A day", "${s.bikeMin} min", { set(s.copy(bikeMin = (s.bikeMin - 10).coerceAtLeast(10))) }, { set(s.copy(bikeMin = (s.bikeMin + 10).coerceAtMost(120))) })
                Planner.Tool.BIKE_WEEKEND -> stepper(tc, "A day", "${s.bikeWeekendMin} min", { set(s.copy(bikeWeekendMin = (s.bikeWeekendMin - 10).coerceAtLeast(10))) }, { set(s.copy(bikeWeekendMin = (s.bikeWeekendMin + 10).coerceAtMost(120))) })
                Planner.Tool.WALKS -> stepper(tc, "Length", "${s.walkMin} min", { set(s.copy(walkMin = (s.walkMin - 10).coerceAtLeast(10))) }, { set(s.copy(walkMin = (s.walkMin + 10).coerceAtMost(90))) })
                Planner.Tool.XFACTOR -> {
                    pick(tc, "Faster session, in turn", s.xWork, XFactor.choices(d.lib)) { set(s.copy(xWork = it)) }
                    stepper(tc, "How often", "every ${s.xEvery} weeks", { set(s.copy(xEvery = (s.xEvery - 1).coerceAtLeast(2))) }, { set(s.copy(xEvery = (s.xEvery + 1).coerceAtMost(4))) })
                    val starts = xStarts(d)
                    val at = starts.indexOf(s.xStart).coerceAtLeast(0)
                    stepper(tc, "Starts", when (s.xStart) { XFactor.START_SIGNS -> "when Form levels off"; XFactor.START_RACE -> "${XFactor.WEEKS_BEFORE} weeks before my race"; else -> runCatching { Swaps.dayLabel(LocalDate.parse(s.xStart)) }.getOrDefault("") },
                        { set(s.copy(xStart = starts[(at - 1).coerceAtLeast(0)])) }, { set(s.copy(xStart = starts[(at + 1).coerceAtMost(starts.lastIndex)])) })
                    val first = XFactor.startOf(d, s.xStart, Planner.window(d, s).first)
                    ui.text(tc, when {
                        s.xWork.isEmpty() -> "Pick a workout first."
                        first == null && s.xStart == XFactor.START_RACE -> "No A or B race inside your plan yet. Add one on the Races page."
                        first == null -> "Planned Form keeps falling, so there is no good week yet."
                        else -> "From ${day(first)}. It trades a little Fitness for speed, so the line goes down. Weeks with a test or race, and the taper, are left alone." +
                            if (s.xStart == XFactor.START_SIGNS) " A plan can't tell how SubT will feel: check the Fitness page before the week comes." else ""
                    }, 12.5f, GymColors.DIM, top = 6)
                }
            }
        }

        val hc = ui.card(col)
        ui.label(hc, "How real", "Allow for missed days takes off about two easy runs a month (the next one runs half as long again) and one weekday ride a fortnight. It only moves the graph: nothing about it is written to intervals.icu.")
        switchRow(hc, "Allow for missed days", "2 easy runs a month, 1 ride a fortnight", s.realistic) { set(s.copy(realistic = it)) }
        stepper(hc, "Run for", "${s.weeks} weeks", { set(s.copy(weeks = (s.weeks - 1).coerceAtLeast(2))) }, { set(s.copy(weeks = (s.weeks + 1).coerceAtMost(12))) })

        ui.button(col, "Save", primary = true) { save(); mode = Mode.COMPARE; editing = null; render() }
        ui.button(col, "Review changes", enabled = r.writes.isNotEmpty()) { save(); openReview(null) }
        if (scenarios.any { it.id == s.id }) ui.button(col, "Delete this scenario") {
            AlertDialog.Builder(this).setTitle("Delete \"${s.name}\"?").setMessage("The scenario goes from this page and can't be brought back. Nothing in intervals.icu changes.")
                .setPositiveButton("Delete") { _, _ ->
                    scenarios.removeAll { it.id == s.id }; picked.remove(s.id)
                    PlannerStore.saveScenarios(this, scenarios); PlannerStore.setPicked(this, picked); PlannerStore.dropDraft(this, s.id)
                    mode = Mode.COMPARE; editing = null; render()
                }
                .setNegativeButton("Cancel", null).show()
        }
        if (PlannerStore.drafts(this).any { it.id == s.id }) ui.button(col, "Discard edits") {
            AlertDialog.Builder(this).setTitle("Discard your edits?").setMessage(if (scenarios.any { it.id == s.id }) "The scenario goes back to how you last saved it." else "This scenario was never saved, so it goes away.")
                .setPositiveButton("Discard") { _, _ -> PlannerStore.dropDraft(this, s.id); mode = Mode.COMPARE; editing = null; render() }
                .setNegativeButton("Cancel", null).show()
        }
    }

    private fun sub(t: Planner.Tool, s: Planner.Scenario): String = when (t) {
        Planner.Tool.SUNDAY -> s.sunday.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "Sunday · pick up to three library workouts"
        Planner.Tool.MIDWEEK -> s.midweek.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "Wednesday · pick up to two library workouts"
        Planner.Tool.EASY_LONG -> "Mon, Fri · to ${s.easyTo} min"
        Planner.Tool.DOUBLE -> "Easy ${s.doubleMin} min at 18:00, one easy day a week"
        Planner.Tool.BIKE -> "Mon to Fri · easy"
        Planner.Tool.BIKE_WEEKEND -> "Sat, Sun · easy"
        Planner.Tool.WALKS -> "Mon, Wed, Fri"
        Planner.Tool.XFACTOR -> "Replaces Thursday's SubT" + (s.xWork.takeIf { it.isNotEmpty() }?.joinToString(", ")?.let { " · $it" } ?: "")
    }

    private fun xStarts(d: Planner.Data): List<String> = listOf(XFactor.START_SIGNS, XFactor.START_RACE) +
        generateSequence(Doubles.monday(d.today).plusWeeks(1)) { it.plusWeeks(1) }.take(12).map { it.toString() }

    private fun toolRow(parent: LinearLayout, t: Planner.Tool, on: Boolean, sub: String, value: String, set: (Boolean) -> Unit) {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(12), 0, 0) }
        r.addView(TextView(this).apply { text = "●"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f); setTextColor(if (on) TOOL_COLOR[t]!! else GymColors.FAINT); setPadding(0, 0, ui.dp(10), 0) })
        val tx = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tx.addView(TextView(this).apply { text = t.label; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
        tx.addView(TextView(this).apply { text = sub; setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f) })
        if (value.isNotEmpty()) tx.addView(TextView(this).apply { text = value; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) })
        r.addView(tx, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(Switch(this).apply { isChecked = on; contentDescription = t.label; setOnCheckedChangeListener { _, v -> set(v) } })
        parent.addView(r)
    }

    private fun switchRow(parent: LinearLayout, title: String, sub: String, on: Boolean, set: (Boolean) -> Unit) {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(8), 0, ui.dp(4)) }
        val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        t.addView(TextView(this).apply { text = title; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
        t.addView(TextView(this).apply { text = sub; setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f) })
        r.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(Switch(this).apply { isChecked = on; contentDescription = title; setOnCheckedChangeListener { _, v -> set(v) } })
        parent.addView(r)
    }

    /** Pick library workouts in the order they are to be used. */
    private fun pick(parent: LinearLayout, title: String, now: List<String>, from: List<Planner.Lib>, set: (List<String>) -> Unit) {
        ui.text(parent, if (now.isEmpty()) "Pick workouts ›" else "Change workouts ›", 13.5f, GymColors.LINK, top = 6).setOnClickListener {
            val names = from.sortedBy { it.name.lowercase(Locale.getDefault()) }.distinctBy { it.name }
            if (names.isEmpty()) { ui.toast("No run of that length in your intervals.icu library"); return@setOnClickListener }
            val order = ArrayList(now.filter { n -> names.any { it.name == n } })
            val labels = names.map { "${it.name} · ${Planner.dur(it.seconds / 60)}" + (it.load?.let { l -> " · load ${l.roundToInt()}" } ?: " · no load yet") }.toTypedArray()
            AlertDialog.Builder(this).setTitle(title)
                .setMultiChoiceItems(labels, BooleanArray(names.size) { names[it].name in order }) { _, i, on -> if (on) order += names[i].name else order.remove(names[i].name) }
                .setPositiveButton("Use") { _, _ -> set(order.take(3)) }
                .setNegativeButton("Cancel", null).show()
        }
    }

    private fun save() {
        val s = editing ?: return
        val i = scenarios.indexOfFirst { it.id == s.id }
        if (i >= 0) scenarios[i] = s else { scenarios.add(s); if (picked.size < Planner.MAX_PICKED) picked.add(s.id) }
        PlannerStore.saveScenarios(this, scenarios); PlannerStore.setPicked(this, picked); PlannerStore.dropDraft(this, s.id)
    }

    // ---------------------------------------------------------------- 3. apply

    /** Opens the review page; [week] (a Sunday) is folded open, the others follow the usual. */
    private fun openReview(week: LocalDate?) {
        mode = Mode.REVIEW; folds.clear(); status = null
        if (week != null) { val mon = Doubles.monday(week); folds[mon] = true }
        render()
    }

    /** Ticked unless you said otherwise; a ride or walk on a race or test day, or the day before, starts unticked. */
    private fun ticked(d: Planner.Data, c: Planner.Change): Boolean = !c.writes || ticks[Planner.key(c)] ?: !(c is Planner.Change.Add && c.date in Planner.guardDays(d))

    private fun title(c: Planner.Change): String = when (c) {
        is Planner.Change.Swap -> "${c.ev.name} → ${c.to.name}"
        is Planner.Change.Resize -> "${c.ev.name} → ${if (c.newName != c.ev.name) c.newName else "${c.toMin} min"}"
        is Planner.Change.Add -> "add ${c.name}"
        is Planner.Change.Slip -> ""
    }

    private fun detail(d: Planner.Data, c: Planner.Change, on: Boolean): String {
        fun steps(t: String?) = t.orEmpty().lines().map { it.trim().removePrefix("-").trim() }.filter { it.isNotEmpty() }.joinToString(" · ").take(90)
        if (!on) {
            val why = if (ticks[Planner.key(c)] == null) Planner.guardReason(d, c.date) else null
            return if (why != null) "Left out: ${why.name} is on ${Swaps.dayLabel(why.date)}. You can tick it." else "You unticked this"
        }
        return when (c) {
            is Planner.Change.Swap -> "library workout, ${Planner.dur(c.to.seconds / 60)}" + if (c.estimate) "" else ", its own load"
            is Planner.Change.Resize -> steps(c.newDescription)
            is Planner.Change.Add -> steps(c.description).ifEmpty { "${c.minutes} min, no steps" } + if (c.startMin > 0) " · at ${Swaps.hhmm(c.startMin)}" else ""
            is Planner.Change.Slip -> ""
        }
    }

    private fun review(d: Planner.Data) {
        val s = editing ?: return
        val all = Planner.result(d, s, dip) ?: return
        val r = Planner.result(d, s, dip) { ticked(d, it) } ?: return
        val base = Planner.result(d, null, dip) ?: return
        val (from, end) = Planner.window(d, s)
        val every = all.writes.sortedWith(compareBy({ it.date }, { it.tool.ordinal }))
        val w = r.writes
        ui.header(col, "Put it in intervals.icu?", "${s.name} · ${w.size} of ${every.size} changes ticked", onBack = { mode = Mode.BUILD; render() })
        if (every.isEmpty()) ui.text(ui.card(col), "Nothing in this scenario changes your calendar.", 14f, GymColors.DIM)
        else {
            val lim = PlannerStore.limits(this)
            fun gain(x: Planner.Result) = Planner.signed1((x.series.ctlOn(all.horizon) ?: 0.0) - (base.series.ctlOn(all.horizon) ?: 0.0))
            fun overs(x: Planner.Result) = Planner.weeks(d, x.series, x.changes, lim, all.horizon).count { it.over }
            val c = ui.card(col)
            ui.label(c, "With what you ticked", "Changed events keep their day and time; their old name, steps and length are kept so Undo can put them back. Added events are new, and Undo removes only those. None of your own events is deleted.")
            ui.row(c, "Fitness on ${day(all.horizon)}", gain(r) + if (w.size < every.size) " (${gain(all)} with all)" else "")
            ui.row(c, "Extra time", "${Planner.dur(r.minutes.values.sum().coerceAtLeast(0))} a week")
            val o = overs(r); val oa = overs(all)
            ui.row(c, "Weeks over your limit", (if (o == 0) "none" else "$o") + if (oa != o) " (${if (oa == 0) "none" else "$oa"} with all)" else "", if (o > 0) GymColors.WARN else GymColors.TEXT)
        }

        every.groupBy { Doubles.monday(it.date) }.entries.forEachIndexed { i, (mon, list) ->
            val open = folds[mon] ?: (i < 2 && folds.values.none { it })
            val n = list.count { ticked(d, it) }
            val c = ui.card(col)
            val h = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            h.addView(TextView(this).apply {
                text = "${if (open) "▾" else "▸"}  WEEK OF ${Swaps.dayLabel(mon).uppercase(Locale.getDefault())} · $n OF ${list.size}"; letterSpacing = 0.06f
                setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setPadding(0, ui.dp(8), 0, ui.dp(8))
                contentDescription = "${if (open) "Close" else "Open"} the week of ${Swaps.dayLabel(mon)}, $n of ${list.size} ticked"
                setOnClickListener { folds[mon] = !open; if (!folds.containsKey(mon.minusWeeks(1)) && i == 1) folds[mon.minusWeeks(1)] = true; render() }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            h.addView(TextView(this).apply {
                text = if (n > 0) "None" else "All"; setTextColor(GymColors.LINK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); setPadding(ui.dp(14), ui.dp(8), 0, ui.dp(8))
                contentDescription = "${if (n > 0) "Untick" else "Tick"} every change in the week of ${Swaps.dayLabel(mon)}"
                setOnClickListener { for (ch in list) ticks[Planner.key(ch)] = n == 0; render() }
            })
            c.addView(h)
            if (open) for (ch in list) changeRow(c, d, ch)
        }

        val ac = ui.card(col)
        if (r.estimate) ui.text(ac, "\"~\" marks a load the app scaled from your own workouts. Once written, intervals.icu scores each workout itself and the graph follows its numbers.", 12.5f, GymColors.DIM)
        if (s.realistic) ui.text(ac, "\"Allow for missed days\" is not written: the calendar gets the full plan.", 12.5f, GymColors.DIM, top = 6)
        val pending = PlannerFlow.pending(this)
        status?.let { ui.text(ac, it, 13f, GymColors.DIM) }
        if (pending != null) ui.text(ac, "A plan applied ${if (pending.day == LocalDate.now().toString()) "today" else pending.day} can still be undone. Undo it before applying another.", 13f, GymColors.WARN, top = 2)
        ui.button(ac, if (w.isEmpty()) "Nothing ticked" else "Apply ${w.size} ${if (w.size == 1) "change" else "changes"}", primary = true, enabled = !busy && w.isNotEmpty() && pending == null && Prefs.credentials(this) != null) {
            AlertDialog.Builder(this).setTitle("Apply in intervals.icu?")
                .setMessage("${w.count { it !is Planner.Change.Add }} events will be changed and ${w.count { it is Planner.Change.Add }} added, from ${day(from)} to ${day(end)}." +
                    (if (w.size < every.size) " The ${every.size - w.size} you left unticked stay as they are." else "") + "\n\nNone of your events is deleted. Undo puts everything back for ${UndoWindow.DAYS} days.")
                .setPositiveButton("Apply") { _, _ -> runWrite("Applying…", "Couldn't apply") { PlannerFlow.apply(applicationContext, s.name, w) } }
                .setNegativeButton("Cancel", null).show()
        }
        if (pending != null) ui.button(ac, "Undo last apply", enabled = !busy) { runWrite("Undoing…", "Couldn't undo") { PlannerFlow.undo(applicationContext) } }
    }

    private fun changeRow(parent: LinearLayout, d: Planner.Data, ch: Planner.Change) {
        val on = ticked(d, ch)
        val name = "${Swaps.dayLabel(ch.date)} · ${title(ch)}"
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(8), 0, ui.dp(8))
            contentDescription = "$name, ${if (on) "ticked" else "not ticked"}"
            setOnClickListener { ticks[Planner.key(ch)] = !on; render() }
        }
        r.addView(TextView(this).apply { text = if (on) "☑" else "☐"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f); setTextColor(if (on) TOOL_COLOR[ch.tool]!! else GymColors.FAINT); setPadding(0, 0, ui.dp(12), 0) })
        val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        t.addView(TextView(this).apply { text = name; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f); setTextColor(if (on) GymColors.TEXT else GymColors.DIM) })
        t.addView(TextView(this).apply { text = detail(d, ch, on); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); setTextColor(GymColors.DIM) })
        r.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(this).apply { text = (if (ch.estimate) "~" else "") + Planner.signed1(ch.loadDelta).removeSuffix(".0"); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); setTextColor(if (on) GymColors.TEXT else GymColors.FAINT); setPadding(ui.dp(10), 0, 0, 0) })
        parent.addView(r)
    }

    // ---------------------------------------------------------------- your limits, week by week

    /** Fitness gained each week against your limit. [open]: opens one week's changes (scenarios only). */
    private fun weekCard(d: Planner.Data, r: Planner.Result, name: String?, until: LocalDate, open: ((LocalDate) -> Unit)?) {
        val lim = PlannerStore.limits(this)
        val weeks = Planner.weeks(d, r.series, r.changes, lim, until)
        if (weeks.isEmpty()) return
        val over = weeks.filter { it.over }
        val c = ui.card(col)
        ui.label(c, "Fitness gained each week", "Each bar is a Monday to Sunday week: Fitness on its Sunday less the Sunday before, the same as intervals.icu's ramp rate that day. The dashed line is your limit; orange is over it. It warns and never blocks. " +
            "Form of −30% is where intervals.icu's High Risk zone starts. Tap a bar to read its week.",
            right = if (over.isEmpty()) "within your limit" else "${over.size} over", rightColor = if (over.isEmpty()) GymColors.DIM else GymColors.WARN)
        if (name != null) ui.text(c, name + if (bold == null) " · tap a scenario's name above to see its weeks" else "", 12.5f, GymColors.DIM, top = 2)
        val pickAt = weeks.indexOfFirst { it.end == weekPick }
        c.addView(PlannerWeeksView(this, weeks, lim.ramp, pickAt) { weekPick = if (weekPick == weeks[it].end) null else weeks[it].end; render() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(150)).apply { topMargin = ui.dp(6) })
        val rows = (over + listOfNotNull(weeks.getOrNull(pickAt)?.takeIf { !it.over })).sortedBy { it.end }
        for (w in rows) {
            ui.text(c, (if (w.over) "⚠ " else "") + "Week ending ${Swaps.dayLabel(w.end)}", 14f, if (w.over) GymColors.WARN else GymColors.TEXT, bold = true, top = 8)
            ui.text(c, "Fitness ${Planner.signed1(w.gain)} · load ${w.load.roundToInt()}" + (w.lowForm?.let { " · lowest Form ${FormCalc.fmt(it)}" } ?: "") +
                (if (w.overForm) " · under your Form limit" else ""), 13f, GymColors.DIM, top = 1)
            if (open != null && r.writes.any { Doubles.monday(it.date) == Doubles.monday(w.end) })
                ui.text(c, "Open that week's changes ›", 13.5f, GymColors.LINK, top = 4).setOnClickListener { open(w.end) }
        }
        ui.text(c, "Your limits: +${f1(lim.ramp)} a week · Form ${FormCalc.fmt(lim.form)} " + if (limitsOpen) "▾" else "▸", 13.5f, GymColors.LINK, top = 10).setOnClickListener { limitsOpen = !limitsOpen; render() }
        if (limitsOpen) {
            fun put(l: Planner.Limits) { PlannerStore.saveLimits(this, l); render() }
            stepper(c, "Fitness per week", "+${f1(lim.ramp)}", { put(lim.copy(ramp = (lim.ramp - 0.5).coerceAtLeast(0.5))) }, { put(lim.copy(ramp = (lim.ramp + 0.5).coerceAtMost(6.0))) })
            stepper(c, "Form not below", FormCalc.fmt(lim.form), { put(lim.copy(form = (lim.form - 5).coerceAtLeast(-50.0))) }, { put(lim.copy(form = (lim.form + 5).coerceAtMost(-5.0))) })
        }
    }

    // ---------------------------------------------------------------- get back by a date

    private fun solve(d: Planner.Data) {
        ui.header(col, "Get back by a date", "Finds the lightest mix of your tools that gets there", onBack = { mode = Mode.COMPARE; render() })
        val base = Planner.result(d, null, dip) ?: run { ui.text(ui.card(col), "Not enough Fitness history from intervals.icu yet.", 14f, GymColors.DIM); return }
        val first = PlannerSolve.firstSunday(d)
        val latest = first.plusWeeks(11).let { m -> if (m.isAfter(d.last)) first.plusWeeks(java.time.temporal.ChronoUnit.WEEKS.between(first, d.last)) else m }
        if (latest.isBefore(first)) { ui.text(ui.card(col), "Your plan in intervals.icu ends before the first Sunday. Plan more weeks there first.", 14f, GymColors.DIM); return }
        val goals = PlannerSolve.Goal.values().filter { it == PlannerSolve.Goal.NUMBER || dip != null }
        val g = goal?.takeIf { it in goals } ?: goals.first().also { goal = it }
        val on = (by ?: first.plusWeeks(3)).coerceIn(first, latest).also { by = it }
        val num = number ?: Math.ceil(base.series.ctlOn(on) ?: 50.0).let { it + 1 }.also { number = it }
        // the two rotations use the workouts you picked in a scenario
        val sun = scenarios.firstOrNull { it.sunday.isNotEmpty() }?.sunday.orEmpty(); val mid = scenarios.firstOrNull { it.midweek.isNotEmpty() }?.midweek.orEmpty()
        val usable = Planner.Tool.values().filter { it != Planner.Tool.XFACTOR && !(it == Planner.Tool.SUNDAY && sun.isEmpty()) && !(it == Planner.Tool.MIDWEEK && mid.isEmpty()) }
        val tools = (solveTools ?: usable.toSet()).intersect(usable.toSet())

        val c = ui.card(col)
        ui.label(c, "Target")
        for (x in goals) ui.chipRow(c, listOf(ui.chip(x.label, x == g) { goal = x; render() }))
        if (g == PlannerSolve.Goal.NUMBER) stepper(c, "Fitness", f1(num), { number = num - 1; render() }, { number = num + 1; render() })
        stepper(c, "By", Swaps.dayLabel(on), { by = on.minusWeeks(1); render() }, { by = on.plusWeeks(1); render() })
        ui.text(c, "Tools it may use (tap to rule one out)", 12.5f, GymColors.DIM, top = 12)
        for (l in usable.chunked(2)) ui.chipRow(c, l.map { t -> ui.chip(t.label, t in tools) { solveTools = if (t in tools) tools - t else tools + t; render() } })
        if (usable.size < Planner.Tool.values().size - 1) ui.text(c, "Long run rotation and Midweek long run join in once you have picked their workouts in a scenario.", 12f, GymColors.FAINT, top = 6)

        val ask = PlannerSolve.Ask(g, on, tools, num, sun, mid, PlannerStore.limits(this))
        val ac = ui.card(col)
        if (asked != ask) {
            asked = ask; answer = null; shownWay = 0
            val dp = dip
            Thread {
                val r = runCatching { PlannerSolve.solve(d, dp, ask) }.onFailure { DebugLog.error("get back by a date", it) }.getOrNull()
                runOnUiThread { if (asked == ask) { answer = r ?: PlannerSolve.Answer(0.0, 0.0, false, emptyList(), null); if (!isFinishing && mode == Mode.SOLVE) render() } }
            }.start()
        }
        val a = answer
        when {
            a == null -> { ui.label(ac, "Ways to get there"); ui.text(ac, "Trying your tools…", 14f, GymColors.DIM, top = 6) }
            a.already -> { ui.label(ac, "Already there"); ui.text(ac, "Your plan as it stands reaches Fitness ${f1(a.now)} by ${day(on)}. Nothing to add.", 14f, GymColors.GOOD, top = 6) }
            a.ways.isEmpty() -> {
                ui.label(ac, "Not by ${day(on)}")
                ui.text(ac, if (tools.isEmpty()) "Pick at least one tool." else "No mix of these tools gets there within your limits (+${f1(ask.limits.ramp)} a week, Form ${FormCalc.fmt(ask.limits.form)}).", 14f, GymColors.WARN, top = 6)
                val e = a.earliest
                if (e != null) { ui.text(ac, "Earliest within them: ${Swaps.dayLabel(e)}.", 14f, top = 4); ui.button(ac, "Use ${day(e)} instead") { by = e; render() } }
                else if (tools.isNotEmpty()) ui.text(ac, "Not in the next 12 weeks either. A later date, a lower target or more tools would help.", 13f, GymColors.DIM, top = 4)
            }
            else -> {
                ui.label(ac, "Ways to get there", "It tries every mix of the tools above and keeps those that reach the target without adding a week over your limits. Loads of longer runs, rides and walks are the app's estimates from your own workouts.")
                val way = a.ways[shownWay.coerceIn(a.ways.indices)]
                fun named(x: PlannerSolve.Way) = x.scenario.copy(id = "s" + System.currentTimeMillis(), name = "By ${day(on)}: ${x.title.lowercase(Locale.ENGLISH)}")
                Planner.result(d, way.scenario, dip) { !(it is Planner.Change.Add && it.date in Planner.guardDays(d)) }?.let { r ->
                    chart(ac, d, base.series, listOf(PlannerChart.Line(way.title, PlannerChart.SLOTS[0], r.series, xDays(r))), null, r.horizon)
                }
                a.ways.forEachIndexed { i, x ->
                    val here = x === way
                    ui.text(ac, (if (here) "● " else "○ ") + x.title, 15f, if (here) GymColors.TEXT else GymColors.DIM, bold = true, top = 12).setOnClickListener { shownWay = i; render() }
                    ui.text(ac, PlannerSolve.words(x.scenario), 13.5f, top = 2)
                    ui.text(ac, "${Planner.dur(x.minutes.coerceAtLeast(0))} more a week · Fitness ${f1(x.ctl)} · lowest Form ${FormCalc.fmt(x.lowestForm)}" +
                        (if (x.weeksOver > 0) " · ⚠ ${x.weeksOver} ${if (x.weeksOver == 1) "week" else "weeks"} over your limit, as in your plan now" else ""), 12.5f, GymColors.DIM, top = 1)
                    ui.smallButtons(ac, listOfNotNull(if (here) null else Triple("Show on graph", false) { shownWay = i; render() }, Triple("Use this", here) { editing = named(x); keepDraft(); mode = Mode.BUILD; render() }))
                }
            }
        }
        ui.text(col, "It keeps your rules: one double a week at most, nothing added on race or test days or the day before, nothing during a trip. It only suggests; you still review and apply.", 12f, GymColors.FAINT, top = 2)
    }

    private fun runWrite(doing: String, failed: String, work: () -> String) {
        busy = true; status = doing
        render()
        Thread {
            val msg = try { work() } catch (e: Exception) { "$failed: ${ErrText.shown("PlannerActivity", e)}" }
            runOnUiThread {
                busy = false; status = msg
                ui.toast(msg)
                if (!isFinishing) { render(); reload() }
            }
        }.start()
    }
}
