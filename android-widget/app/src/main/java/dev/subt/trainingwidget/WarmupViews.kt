package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.time.LocalDate
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** One end of a loaded bar: the collar and the plates of that side, heaviest first, drawn taller the heavier they are. */
class PlatesView(ctx: Context, private val side: List<Double>) : View(ctx) {
    private val d = resources.displayMetrics.density
    private fun p(c: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c }
    init { contentDescription = "Each side: " + Plates.sideText(side) }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (112 * d).roundToInt())

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val cy = height / 2f
        val grey = p(0xFF9AA0AC.toInt())
        c.drawRect(0f, cy - 4 * d, w, cy + 4 * d, grey)
        c.drawRect(48 * d, cy - 12 * d, 56 * d, cy + 12 * d, grey)
        if (side.isEmpty()) return
        val x0 = 59 * d; val gap = 3 * d
        val pw = min(22 * d, (w - x0 - 12 * d) / side.size - gap)
        val top = max(45.0, side.max())
        var x = x0
        for (v in side) {
            val h = (30 + 70 * Math.sqrt(v / top)).toFloat() * d
            c.drawRoundRect(RectF(x, cy - h / 2, x + pw, cy + h / 2), 4 * d, 4 * d, p(GymColors.LINK))
            val t = p(0xFFFFFFFF.toInt()).apply { textAlign = Paint.Align.CENTER; textSize = 11 * d; typeface = Typeface.DEFAULT_BOLD }
            val s = Plates.num(v)
            while (t.textSize > 5 * d && t.measureText(s) > pw - d) t.textSize -= 0.5f * d
            c.drawText(s, x + pw / 2, cy + 4 * d, t)
            x += pw + gap
        }
    }
}

/** Small pieces shared by the gym day and the gym logger. */
internal object WarmupViews {
    /** "Plates for 225 lb": the picture, the plates for each side, and the closest weight when it can't be loaded. */
    fun platesDialog(a: Activity, ui: GymUi, kg: Double?, rig: WarmRig) {
        val l = Plates.forKg(kg, rig.barLb, rig.plates) ?: return
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(20), ui.dp(18), ui.dp(20), ui.dp(20)) }
        ui.text(box, "Plates for ${Plates.num(l.target)} lb", 18f, bold = true)
        ui.text(box, "Each side of a ${Plates.num(rig.barLb)} lb bar", 13f, GymColors.DIM, top = 2)
        ui.addView(box, PlatesView(a, l.side), top = 10)
        ui.text(box, Plates.sideText(l.side), 22f, bold = true, top = 8)
        if (!l.exact) ui.text(box, "${Plates.num(l.target)} lb can't be loaded: closest ${Plates.num(l.total)} lb. Your weight isn't changed.", 13f, GymColors.WARN, top = 4)
        ui.text(box, (if (rig.gym.isBlank()) "Plates your gym has" else "Plates at ${rig.gym}") + ": " + (rig.plates.joinToString(", ") { Plates.num(it) }.ifEmpty { "none" }) + ". Change them in Settings › Gym.", 12.5f, GymColors.DIM, top = 8)
        CalSheet.show(a, ui, box)
    }

    private fun choice(ui: GymUi, t: String, on: Boolean, f: () -> Unit) = TextView(ui.a).apply {
        text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f); gravity = Gravity.CENTER; setTextColor(if (on) 0xFF0B0E13.toInt() else GymColors.TEXT)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); setPadding(ui.dp(16), ui.dp(9), ui.dp(16), ui.dp(9))
        background = GradientDrawable().apply { cornerRadius = ui.dp(20).toFloat(); if (on) setColor(GymColors.GOOD) else setStroke(ui.dp(1), 0xFF464E60.toInt()) }
        setOnClickListener { f() }
    }

    /** "Keep them in the routine?" in the Finish sheet: one answer for all the warm-up sets added today. */
    fun keepCard(a: Activity, ui: GymUi, warm: List<GymLogCalc.Change>, onChange: () -> Unit): View {
        val item = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(12))
            background = GradientDrawable().apply { cornerRadius = ui.dp(10).toFloat(); setColor(0xFF1E232E.toInt()) }
        }
        ui.text(item, "Warm-up sets: keep them in the routine?", 15f, bold = true)
        for (c in warm) ui.text(item, c.text, 12.5f, GymColors.DIM, top = 3)
        ui.text(item, "Keep also saves them to the Hevy routine for next time. Just today: only in this workout.", 12.5f, GymColors.DIM, top = 4)
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(10), 0, 0) }
        item.addView(row)
        fun draw() {
            row.removeAllViews()
            val keep = warm.any { it.ticked }
            fun set(v: Boolean) { warm.forEach { it.ticked = v }; draw(); onChange() }
            row.addView(choice(ui, "Keep", keep) { set(true) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ui.dp(8) })
            row.addView(choice(ui, "Just today", !keep) { set(false) })
        }
        draw()
        return item
    }

    fun pill(ui: GymUi, t: String, f: () -> Unit) = choice(ui, t, false, f)
}

/**
 * Warm-up sets on a planned gym session's screen: a card per weighted exercise with "Use suggestion" and "Add my own", rows you can change,
 * and Save. Kept by the screen while it is open, so a redraw doesn't lose what you typed.
 */
class WarmupCards(private val ui: GymUi, private val date: LocalDate, val eventId: Long?, private val b: GymPlan.Built) {
    private class Row(var kg: Double?, var reps: Int?)
    private class Ex(val p: PEx, val nth: Int, val gear: WarmupPlan.Gear, val topKg: Double?, val head: String) {
        val rows = ArrayList<Row>()
        /** Where the rows came from: "suggested", "from the routine", "saved", or "yours". */
        var source = ""
        var dirty = false
        /** You have saved something for this exercise and day (also "none"). */
        var saved = false
        val routineWarm get() = p.sets.any { it.warmup }
    }

    private val a = ui.a
    private val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    private var status = "Reading the routine…"
    private var exs: List<Ex> = emptyList()
    private var routine: HevyLib.Routine? = null
    private var entry: WarmEntry? = null
    private var rig = WarmupStore.rig(a, date)

    init { draw(); load() }

    fun addTo(parent: LinearLayout) {
        (box.parent as? ViewGroup)?.removeView(box)
        parent.addView(box)
    }

    private fun dayWord() = when (date) {
        LocalDate.now() -> "today"
        LocalDate.now().plusDays(1) -> "tomorrow"
        else -> Gym.dayLabel(date)
    }

    /** The routine the logger would open for this session (its hevy-routine line, its name, else the app's own routine for the day). */
    private fun load() {
        val app = a.applicationContext
        Thread {
            var why = "Couldn't read the routine from Hevy. Check the connection and open this day again."
            val r = runCatching {
                val key = SecureKey.loadHevy(app) ?: return@runCatching null
                var lib = HevyLib.cached(app)
                if (lib == null || System.currentTimeMillis() - lib.at > 10 * 60_000L) lib = runCatching { HevyLib.fetch(app, key) }.getOrNull() ?: lib
                val creds = Prefs.credentials(app)
                val eid: Long? = eventId
                val ev: JSONObject? = if (eid != null && creds != null) runCatching { GymIcu(creds).getEvent(eid) }.getOrNull() else null
                val name = ev?.optString("name") ?: b.items.firstOrNull { eventId != null && it.eventId == eventId }?.name
                val own = GymPlan.calendarSession(b, date)?.takeIf { it.kind != Gym.Kind.NONE }?.let { GymStore.routineIds(app)[GymPlan.routineTitle(app, it)] }
                val id = GymLogCalc.routineIdIn(ev?.optString("description"))
                    ?: name?.let { n -> lib?.let { l -> GymLogCalc.matchRoutine(n, l.routines.map { it.id to it.title }) } } ?: own
                if (id == null) { why = "Warm-up sets need a Hevy routine: this session doesn't name one."; return@runCatching null }
                lib?.routines?.firstOrNull { it.id == id } ?: HevyLib.routineFresh(app, id)
            }.onFailure { DebugLog.error("warm-ups: reading the routine for $date failed", it) }.getOrNull()
            val saved = if (r == null) null else runCatching { WarmupStore.find(app, date, eventId, r.id) }.getOrNull()
            val live = date == LocalDate.now() && GymLogStore.hasLive(app)
            a.runOnUiThread {
                routine = r; entry = saved
                exs = if (r == null) emptyList() else build(r, saved)
                status = when {
                    r == null -> why
                    live -> "Today's workout has already started: change its sets in the logger."
                    exs.isEmpty() -> "No weighted exercises in ${r.title}."
                    else -> ""
                }
                if (live) exs = emptyList()
                draw()
            }
        }.start()
    }

    private fun build(r: HevyLib.Routine, saved: WarmEntry?): List<Ex> {
        // the app's own compound routine: its main lift is planned at the training max's weight, which the routine may not have yet
        val s = GymPlan.calendarSession(b, date)
        val main = if (s?.kind == Gym.Kind.COMPOUND && s.lift != null && GymStore.routineIds(a)[GymPlan.routineTitle(a, s)] == r.id)
            GymPlan.workPlanFor(b, s).let { if (s.technique) Gym.techniquePlan(it) else it } else null
        val nth = WarmupPlan.nths(r.plan.map { it.templateId })
        return r.plan.mapIndexedNotNull { i, p ->
            val gear = WarmupPlan.gear(p)
            if (gear == WarmupPlan.Gear.NONE || p.templateId.isBlank()) return@mapIndexedNotNull null
            val plan = main?.takeIf { Gym.liftOfExercise(p.title) == s?.lift }
            val top = plan?.let { Gym.lbToKg(max(it.weight, it.topWeight ?: 0.0)) } ?: WarmupPlan.topKg(p)
            val x = Ex(p, nth[i], gear, top, plan?.text ?: GymLogCalc.setsText(p.sets.filter { !it.warmup }, p.timed))
            val mine = saved?.exs?.firstOrNull { it.templateId == p.templateId && it.nth == nth[i] }
            if (mine != null) { mine.sets.forEach { x.rows += Row(it.kg, it.reps) }; x.saved = true; x.source = "saved" }
            else if (x.routineWarm) { p.sets.filter { it.warmup }.forEach { x.rows += Row(it.kg, it.reps) }; x.source = "from the routine" }
            x
        }
    }

    private fun suggestion(x: Ex) = WarmupPlan.suggest(x.topKg, x.gear, x.p.title, rig)

    private fun draw() {
        box.removeAllViews()
        if (status.isNotEmpty()) {
            val c = ui.card(box)
            ui.label(c, "Warm-up sets")
            ui.text(c, status, 13f, GymColors.DIM, top = 4)
        }
        for (x in exs) card(x)
        if (exs.isEmpty()) return
        ui.text(box, "Tap a weight or reps to change it.\nSuggestions are only added when you tap.\nThey're in the app's own gym logger (▶ Start here), not when you start in Hevy.", 12.5f, GymColors.DIM).setPadding(ui.dp(4), 0, 0, ui.dp(10))
        if (date == LocalDate.now()) ui.button(box, "▶  Start here") { GymLogActivity.open(a, routine?.id, eventId, false) }
            .apply { (layoutParams as? LinearLayout.LayoutParams)?.bottomMargin = ui.dp(10) }
    }

    private fun tv(t: CharSequence, sp: Float, color: Int, bold: Boolean = false) = TextView(a).apply {
        text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    private fun line(left: View, right: String, rightColor: Int = GymColors.DIM) = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(tv(right, 12.5f, rightColor).apply { gravity = Gravity.END; setPadding(ui.dp(8), 0, 0, 0) })
    }

    private fun numBox(value: String, hint: String, decimal: Boolean, f: (String) -> Unit) = EditText(a).apply {
        setText(value); this.hint = hint; setTextColor(GymColors.TEXT); setHintTextColor(GymColors.FAINT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        gravity = Gravity.CENTER; setSingleLine(); setSelectAllOnFocus(true); setPadding(ui.dp(4), ui.dp(7), ui.dp(4), ui.dp(7))
        inputType = if (decimal) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL else InputType.TYPE_CLASS_NUMBER
        background = GradientDrawable().apply { cornerRadius = ui.dp(8).toFloat(); setColor(0xFF14171D.toInt()) }
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { f(s?.toString().orEmpty()) }
        })
    }

    private fun fill(x: Ex, sets: List<WarmSet>, source: String) {
        x.rows.clear(); sets.forEach { x.rows += Row(it.kg, it.reps) }
        x.source = source; x.dirty = true
        draw()
    }

    private fun card(x: Ex) {
        val c = ui.card(box)
        c.addView(line(tv(x.p.title, 16.5f, GymColors.TEXT, bold = true), x.head))
        val sug = suggestion(x)
        if (x.rows.isEmpty() && !x.dirty) {
            ui.text(c, if (x.saved) "No warm-up sets for ${dayWord()}" else "no warm-up sets yet", 12.5f, GymColors.DIM, top = 2)
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(10), 0, 0) }
            fun add(v: View) = row.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ui.dp(8) })
            if (sug.isNotEmpty()) add(WarmupViews.pill(ui, "Use suggestion") { fill(x, sug, "suggested") })
            add(WarmupViews.pill(ui, "Add my own") { fill(x, listOf(WarmSet(null, null)), "yours") })
            c.addView(row)
            return
        }
        c.addView(line(tv("Warm-up sets", 13.5f, GymColors.WARN, bold = true), x.source).apply { setPadding(0, ui.dp(8), 0, ui.dp(4)) })
        // Save shows once something changed; typing only shows it, so the keyboard stays up
        val saveBox = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        fun showSave() {
            saveBox.removeAllViews()
            if (x.dirty) ui.button(saveBox, "Save for ${dayWord()}", primary = true) { save(x) }
            else if (x.saved) ui.text(saveBox, "Saved for ${dayWord()} ✓", 13f, GymColors.GOOD, top = 8)
        }
        fun edited() { if (!x.dirty) { x.dirty = true; showSave() } }
        for (r in x.rows.toList()) {
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(3), 0, ui.dp(3)) }
            row.addView(tv("W", 14f, GymColors.WARN, bold = true), LinearLayout.LayoutParams(ui.dp(26), ViewGroup.LayoutParams.WRAP_CONTENT))
            row.addView(numBox(r.kg?.takeIf { it > 0 }?.let { GymLogCalc.lbNum(it) } ?: "", "lb", true) { v ->
                r.kg = v.replace(',', '.').toDoubleOrNull()?.let { GymLogCalc.kg(it) }; edited()
            }, LinearLayout.LayoutParams(ui.dp(72), ViewGroup.LayoutParams.WRAP_CONTENT))
            row.addView(tv(" lb  × ", 14f, GymColors.DIM))
            row.addView(numBox(r.reps?.toString() ?: "", "reps", false) { v -> r.reps = v.trim().toIntOrNull(); edited() },
                LinearLayout.LayoutParams(ui.dp(52), ViewGroup.LayoutParams.WRAP_CONTENT))
            row.addView(tv("Remove", 13f, GymColors.FAINT).apply {
                gravity = Gravity.END; setPadding(ui.dp(8), ui.dp(8), 0, ui.dp(8)); setOnClickListener { x.rows.remove(r); x.dirty = true; draw() }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            c.addView(row)
        }
        if (x.rows.isEmpty()) ui.text(c, "None: save to go straight to the work sets", 13f, GymColors.DIM, top = 2)
        ui.text(c, "+ Add a warm-up set", 13.5f, GymColors.LINK, bold = true).apply {
            setPadding(0, ui.dp(10), 0, ui.dp(2))
            setOnClickListener { val last = x.rows.lastOrNull(); x.rows += Row(last?.kg, last?.reps); x.dirty = true; draw() }
        }
        if (sug.isNotEmpty() && x.source != "suggested") ui.text(c, "Use suggestion instead", 13.5f, GymColors.LINK, bold = true).apply {
            setPadding(0, ui.dp(8), 0, ui.dp(2)); setOnClickListener { fill(x, sug, "suggested") }
        }
        c.addView(saveBox)
        showSave()
    }

    private fun save(x: Ex) {
        if (PreviewStore.active(a)) { ui.toast(PreviewStore.NOTHING_SAVED); return }
        val r = routine ?: return
        x.rows.removeAll { WarmSet(it.kg, it.reps).blank }
        val old = entry
        if (x.rows.isEmpty() && !x.routineWarm && old?.exs.orEmpty().none { it.templateId == x.p.templateId && it.nth == x.nth }) {
            // nothing typed and nothing to take away: nothing to save
            x.dirty = false; x.source = ""; draw(); return
        }
        entry = WarmupStore.saveExercise(a, old, date, eventId, r.id, WarmEx(x.p.templateId, x.p.title, x.nth, x.rows.map { WarmSet(it.kg, it.reps) }))
        x.dirty = false; x.saved = true
        if (x.source != "suggested") x.source = "yours"
        DebugLog.decision(a, "warm-ups: saved ${x.rows.size} sets for one exercise on $date (tap)")
        draw()
    }
}

/** Settings › Gym: the warm-up steps, the rounding for dumbbells and machines, and each gym's bar and plates. */
object WarmupSettings {
    fun block(a: Activity): View {
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        build(GymUi(a), box)
        return box
    }

    private fun build(ui: GymUi, box: LinearLayout) {
        val a = ui.a
        box.removeAllViews()
        fun rebuild() = build(ui, box)
        fun chips(l: List<View>) = ui.addView(box, FlowRow(a, ui.dp(6)).apply { l.forEach { addView(it, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)) } }, top = 8)
        val steps = WarmupStore.steps(a)
        ui.text(box, "Warm-up steps", 15f, bold = true, top = 8)
        chips(steps.mapIndexed { i, s -> ui.chip(s.text, true) { stepDialog(ui, steps, i) { rebuild() } } } +
            ui.chip("+ Step", false) { stepDialog(ui, steps, -1) { rebuild() } } + ui.chip("Reset", false) { WarmupStore.setSteps(a, null); rebuild() })
        ui.text(box, "Tap one to change it. Hevy's own default is 40 / 60 / 80%.\nHolds and planks get no warm-up sets.", 12.5f, GymColors.DIM, top = 6)

        ui.text(box, "Dumbbells and machines: round to", 14f, top = 12)
        val round = WarmupStore.roundLb(a)
        chips(listOf(2.5, 5.0, 10.0).map { v -> ui.chip("${Plates.num(v)} lb", v == round) { WarmupStore.setRoundLb(a, v); rebuild() } })

        for (g in GymHours.GYMS) {
            val have = WarmupStore.plates(a, g)
            ui.text(box, "Plates at ${GymHours.Store.name(a, g)}", 15f, bold = true, top = 16)
            chips((Plates.COMMON + have).distinct().sortedDescending().map { p ->
                ui.chip(Plates.num(p), p in have) { WarmupStore.setPlates(a, g, if (p in have) have - p else have + p); rebuild() }
            } + ui.chip("+ Other", false) { weightDialog(ui, "Another plate, lb", 0.25, 200.0) { WarmupStore.setPlates(a, g, have + it); rebuild() } })
            val bar = WarmupStore.bar(a, g)
            ui.text(box, "Bar", 14f, GymColors.DIM, top = 8)
            chips(listOf(45.0, 35.0).map { v -> ui.chip("${Plates.num(v)} lb", v == bar) { WarmupStore.setBar(a, g, v); rebuild() } } +
                ui.chip(if (bar == 45.0 || bar == 35.0) "Other" else "${Plates.num(bar)} lb", bar != 45.0 && bar != 35.0) { weightDialog(ui, "Bar weight, lb", 1.0, 200.0) { WarmupStore.setBar(a, g, it); rebuild() } })
        }
        ui.text(box, "The app takes it that a gym has enough of each plate. Warm-up sets go to Hevy as warm-up sets and don't count as work sets.", 12.5f, GymColors.DIM, top = 10)
    }

    private fun field(ui: GymUi, value: String, hint: String, decimal: Boolean) = CalSheet.input(ui.a, ui, value, hint).apply {
        inputType = if (decimal) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL else InputType.TYPE_CLASS_NUMBER
    }

    private fun weightDialog(ui: GymUi, title: String, lo: Double, hi: Double, then: (Double) -> Unit) {
        val f = field(ui, "", "lb", true)
        AlertDialog.Builder(ui.a).setTitle(title).setView(f).setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val v = f.text.toString().replace(',', '.').toDoubleOrNull()?.let { Gym.roundTo(it, 0.25) }
                if (v == null || v < lo || v > hi) ui.toast("Type a weight from ${Plates.num(lo)} to ${Plates.num(hi)} lb") else then(v)
            }.show()
    }

    private fun stepDialog(ui: GymUi, steps: List<WarmStep>, i: Int, then: () -> Unit) {
        val a = ui.a
        val s = steps.getOrNull(i)
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0) }
        val pct = field(ui, s?.pct?.toString() ?: "", "% of the work weight", false)
        val reps = field(ui, s?.reps?.toString() ?: "", "Reps", false)
        ui.text(col, "% of the work weight (leave empty for the empty bar)", 12.5f, GymColors.DIM)
        ui.addView(col, pct, top = 4)
        ui.text(col, "Reps", 12.5f, GymColors.DIM, top = 8)
        ui.addView(col, reps, top = 4)
        val d = AlertDialog.Builder(a).setTitle(if (s == null) "Add a step" else "Change ${s.text}").setView(col).setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val t = pct.text.toString().trim()
                val p = t.toIntOrNull(); val r = reps.text.toString().trim().toIntOrNull()
                if ((t.isNotEmpty() && (p == null || p !in 1..99)) || r == null || r !in 1..50) ui.toast("Use 1 to 99% and 1 to 50 reps")
                else { WarmupStore.setSteps(a, steps.filterIndexed { k, _ -> k != i } + WarmStep(p, r)); then() }
            }
        if (s != null) d.setNeutralButton("Remove") { _, _ -> WarmupStore.setSteps(a, steps.filterIndexed { k, _ -> k != i }); then() }
        d.show()
    }
}
