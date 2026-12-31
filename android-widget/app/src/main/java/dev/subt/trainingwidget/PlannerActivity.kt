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
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, PlannerActivity::class.java).apply { if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        }

        private val TOOL_COLOR = mapOf(
            Planner.Tool.SUNDAY to 0xFFE24D8B.toInt(), Planner.Tool.MIDWEEK to 0xFFD28E05.toInt(), Planner.Tool.EASY_LONG to 0xFF338CED.toInt(),
            Planner.Tool.DOUBLE to 0xFF338CED.toInt(), Planner.Tool.BIKE to 0xFFE76624.toInt(), Planner.Tool.BIKE_WEEKEND to 0xFFE76624.toInt(),
            Planner.Tool.WALKS to 0xFF00A888.toInt())
        private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    }

    private enum class Mode { COMPARE, BUILD, REVIEW }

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
            "review" -> { editing = scenarios.firstOrNull(); if (editing != null) mode = Mode.REVIEW }
        }
        // the phone was turned (or the page was rebuilt): the same screen, with your edits
        savedInstanceState?.getString("editing")?.let { j ->
            runCatching { editing = PlannerStore.scenario(org.json.JSONObject(j)); mode = Mode.valueOf(savedInstanceState.getString("mode")!!) }.onFailure { editing = null; mode = Mode.COMPARE }
        }
        render()
        reload()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        editing?.let { out.putString("editing", PlannerStore.toJson(it).toString()); out.putString("mode", mode.name) }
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
            Mode.COMPARE -> super.onBackPressed()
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
                r.onSuccess { data = it; setUp() }.onFailure { e -> if (data == null) status = "Couldn't read intervals.icu: ${ErrText.shown("PlannerActivity", e)}" }
                if (!isFinishing) render()
            }
        }.start()
    }

    // ---------------------------------------------------------------- pieces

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
        when (mode) { Mode.COMPARE -> compare(d); Mode.BUILD -> build(d); Mode.REVIEW -> review(d) }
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
        val lines = shown.mapIndexedNotNull { i, s -> results[s.id]?.let { PlannerChart.Line(s.name, PlannerChart.SLOTS[i], it.series) } }
        val until = (shown.mapNotNull { results[it.id]?.horizon } + d.today.plusWeeks(8)).max()
        val c = ui.card(col)
        ui.label(c, "Fitness", "White is Fitness had the dip not happened: every day from the dip on gets your usual load for that weekday before it (the higher of your last two or four weeks, and never less than what holds Fitness level). " +
            "Grey dashed is your plan as it stands in intervals.icu. A coloured line is a ticked scenario: intervals.icu's own loads, with each tool's change added and Fitness (42 days) and Fatigue (7 days) played forward. " +
            "Back is the first day Fitness is where it was before the dip. Level is the first day within ${Planner.LEVEL_WITHIN} of the white line.")
        chart(c, d, base.series, lines, bold?.let { b -> shown.indexOfFirst { it.id == b }.takeIf { it >= 0 } }, until)

        val planMin = Planner.plannedMinutesPerWeek(d, 8)
        val pc = ui.card(col)
        row(pc, PlannerChart.PLAN, "Current plan", summary(base, planMin), ticked = null, isBold = false, onTick = null, onName = { bold = null; render() }, onEdit = null)
        val drafts = PlannerStore.drafts(this)
        for (s in scenarios) {
            val r = results[s.id] ?: continue
            val slot = shown.indexOf(s)
            row(pc, if (slot >= 0) PlannerChart.SLOTS[slot] else GymColors.FAINT, s.name,
                summary(r, Planner.plannedMinutesPerWeek(d, s.weeks) + r.minutes.values.sum()) + (if (r.estimate) " · est." else "") + (if (drafts.any { it.id == s.id }) " · unsaved edits: tap Edit" else ""),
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
        chart(cc, d, base.series, listOf(PlannerChart.Line(s.name, PlannerChart.SLOTS[0], r.series)), null, r.horizon)
        val parts = Planner.Tool.values().filter { (r.shares[it] ?: 0.0) > 0.0 }
        if (parts.isNotEmpty()) cc.addView(BandViews.stripView(this, parts.map { r.shares[it]!! }, parts.map { TOOL_COLOR[it]!! }, resources.displayMetrics.widthPixels - ui.dp(52)))

        val tc = ui.card(col)
        ui.label(tc, "Your tools")
        val runs = d.lib.filter { it.type.contains("Run", true) }
        for (t in Planner.Tool.values()) {
            val on = t in s.on
            val share = r.shares[t]; val mins = r.minutes[t]
            val est = r.changes.any { it.tool == t && it.estimate }
            val value = if (!on) "" else if (r.changes.none { it.tool == t }) "nothing to change" else
                Planner.signed1(share ?: 0.0) + (if (est) " est." else "") + (mins?.takeIf { it != 0 }?.let { " · ${if (it > 0) "+" else "−"}${Planner.dur(Math.abs(it))} a week" } ?: "")
            toolRow(tc, t, on, sub(t, s), value) { v -> set(s.copy(on = if (v) s.on + t else s.on - t)) }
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
            }
        }

        val hc = ui.card(col)
        ui.label(hc, "How real", "Allow for missed days takes off about two easy runs a month (the next one runs half as long again) and one weekday ride a fortnight. It only moves the graph: nothing about it is written to intervals.icu.")
        switchRow(hc, "Allow for missed days", "2 easy runs a month, 1 ride a fortnight", s.realistic) { set(s.copy(realistic = it)) }
        stepper(hc, "Run for", "${s.weeks} weeks", { set(s.copy(weeks = (s.weeks - 1).coerceAtLeast(2))) }, { set(s.copy(weeks = (s.weeks + 1).coerceAtMost(12))) })

        ui.button(col, "Save", primary = true) { save(); mode = Mode.COMPARE; editing = null; render() }
        ui.button(col, "Review changes", enabled = r.writes.isNotEmpty()) { save(); mode = Mode.REVIEW; render() }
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
    }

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

    private fun describe(c: Planner.Change): String = when (c) {
        is Planner.Change.Swap -> "${Swaps.dayLabel(c.date)}: ${c.ev.name} → ${c.to.name} (${if (c.estimate) "about " else ""}${Planner.signed1(c.loadDelta)} load)"
        is Planner.Change.Resize -> "${Swaps.dayLabel(c.date)}: ${c.ev.name}, ${c.ev.minutes} → ${c.toMin} min (about ${Planner.signed1(c.loadDelta)} load)"
        is Planner.Change.Add -> "${Swaps.dayLabel(c.date)}: add ${c.name} (about ${Planner.signed1(c.loadDelta)} load)"
        is Planner.Change.Slip -> ""
    }

    private fun review(d: Planner.Data) {
        val s = editing ?: return
        val r = Planner.result(d, s, dip) ?: return
        val (from, end) = Planner.window(d, s)
        ui.header(col, "Put it in intervals.icu?", "${s.name} · ${day(from)} to ${day(end)}", onBack = { mode = Mode.BUILD; render() })
        val w = r.writes
        val c = ui.card(col)
        ui.label(c, "What changes", "Changed events keep their day and time; their old name, steps and length are kept so Undo can put them back. Added events are new, and Undo removes only those. None of your own events is deleted.")
        for (t in Planner.Tool.values()) {
            val cs = w.filter { it.tool == t }
            if (cs.isEmpty()) continue
            val adds = cs.count { it is Planner.Change.Add }
            ui.row(c, t.label, listOfNotNull((cs.size - adds).takeIf { it > 0 }?.let { "$it changed" }, adds.takeIf { it > 0 }?.let { "$it added" }).joinToString(", "))
        }
        if (w.isEmpty()) ui.text(c, "Nothing in this scenario changes your calendar.", 14f, GymColors.DIM, top = 6)
        val lc = ui.card(col)
        ui.label(lc, "First changes")
        for (ch in w.sortedBy { it.date }.take(10)) ui.text(lc, "• " + describe(ch), 13.5f, GymColors.TEXT, top = 4)
        if (w.size > 10) ui.text(lc, "and ${w.size - 10} more", 13f, GymColors.DIM, top = 6)
        if (r.estimate) ui.text(lc, "\"About\" marks a load the app scaled from your own workouts. Once written, intervals.icu scores each workout itself and the graph follows its numbers.", 12.5f, GymColors.DIM, top = 8)
        if (s.realistic) ui.text(lc, "\"Allow for missed days\" is not written: the calendar gets the full plan.", 12.5f, GymColors.DIM, top = 6)

        val ac = ui.card(col)
        val pending = PlannerFlow.pending(this)
        status?.let { ui.text(ac, it, 13f, GymColors.DIM) }
        if (pending != null) ui.text(ac, "A plan applied ${if (pending.day == LocalDate.now().toString()) "today" else pending.day} can still be undone. Undo it before applying another.", 13f, GymColors.WARN, top = 2)
        ui.button(ac, "Apply", primary = true, enabled = !busy && w.isNotEmpty() && pending == null && Prefs.credentials(this) != null) {
            AlertDialog.Builder(this).setTitle("Apply in intervals.icu?")
                .setMessage("${w.count { it !is Planner.Change.Add }} events will be changed and ${w.count { it is Planner.Change.Add }} added, from ${day(from)} to ${day(end)}.\n\nNone of your events is deleted. Undo puts everything back for ${UndoWindow.DAYS} days.")
                .setPositiveButton("Apply") { _, _ -> runWrite("Applying…", "Couldn't apply") { PlannerFlow.apply(applicationContext, s.name, w) } }
                .setNegativeButton("Cancel", null).show()
        }
        if (pending != null) ui.button(ac, "Undo last apply", enabled = !busy) { runWrite("Undoing…", "Couldn't undo") { PlannerFlow.undo(applicationContext) } }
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
