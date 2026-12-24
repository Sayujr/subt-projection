package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import java.time.LocalDate
import java.time.LocalDateTime

/** Keeps [Habits] on this phone: the switch, the list and one entry per answered day. Never logged, never sent anywhere. */
object HabitsStore {
    private const val PREFS = "habits"
    private const val K_ON = "on"
    private const val K_LIST = "list"
    /** Followed by the day: a_2030-01-31. */
    const val DAY = "a_"

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun on(ctx: Context): Boolean = sp(ctx).getBoolean(K_ON, false)

    fun load(ctx: Context): Habits.State {
        val p = sp(ctx)
        val days = HashMap<LocalDate, Map<String, Boolean>>()
        for ((k, v) in p.all) if (k.startsWith(DAY)) {
            val d = runCatching { LocalDate.parse(k.removePrefix(DAY)) }.getOrNull() ?: continue
            Habits.decodeDay(v as? String).takeIf { it.isNotEmpty() }?.let { days[d] = it }
        }
        return Habits.State(p.getBoolean(K_ON, false), Habits.decodeList(p.getString(K_LIST, null)), days)
    }

    /** Saves [s], writing only what changed. */
    fun save(ctx: Context, s: Habits.State) {
        val old = load(ctx)
        val e = sp(ctx).edit()
        if (s.on != old.on) e.putBoolean(K_ON, s.on)
        if (s.habits != old.habits) e.putString(K_LIST, Habits.encodeList(s.habits))
        for (d in old.days.keys - s.days.keys) e.remove(DAY + d)
        for ((d, m) in s.days) if (old.days[d] != m) e.putString(DAY + d, Habits.encodeDay(m))
        e.apply()
    }
}

/** The morning card on Today, the line on Recovery and Settings › Daily habits. Nothing is drawn, except in Settings, while the switch is off. */
object HabitsUi {
    /** The answered mark of the card in [CardLines], per day. */
    const val CARD = "habits"

    /** The time the card goes by (replaced in tests). */
    internal var clock: () -> LocalDateTime = { LocalDateTime.now() }

    /** Taps not saved yet, for the day they belong to. */
    private var draft: Pair<LocalDate, MutableMap<String, Boolean>>? = null
    /** The day just saved: one line until you leave the screen. */
    private var saved: LocalDate? = null
    /** Opened again with Change. */
    private var editing: LocalDate? = null

    internal fun reset() { draft = null; saved = null; editing = null }

    fun open(ctx: Context) = ctx.startActivity(Intent(ctx, HabitsActivity::class.java)
        .apply { if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })

    // ---------------------------------------------------------------- Today

    fun todayCard(a: Activity, col: LinearLayout, redraw: () -> Unit) {
        if (!HabitsStore.on(a)) return
        val now = clock()
        val day = now.toLocalDate().minusDays(1)
        val s = HabitsStore.load(a)
        val active = Habits.active(s)
        if (active.isEmpty()) return
        val open = editing == day || Habits.cardShows(s, now, CardLines.answered(a, CARD, day.toString()))
        if (!open) {
            if (saved == day) CardLines.add(a, col, "Yesterday: ${Habits.dayText(active, Habits.answers(s, day))}",
                listOf(CardLines.Action("Change") { editing = day; draft = null; redraw() }))
            return
        }
        val picks = draft?.takeIf { it.first == day }?.second ?: Habits.answers(s, day).toMutableMap().also { draft = day to it }
        val ui = GymUi(a)
        val c = ui.card(col)
        ui.text(c, "Yesterday · Tap what was true", Ui.LEAD, bold = true)
        answers(ui, c, active, picks) { p ->
            HabitsStore.save(a, Habits.setDay(HabitsStore.load(a), day, p))
            CardLines.setAnswered(a, CARD, day.toString())
            draft = null; editing = null; saved = day
            forgetWhenLeft(a)
            redraw()
        }
    }

    /** The saved line goes once the screen has been left. */
    private fun forgetWhenLeft(a: Activity) {
        val app = a.application ?: return
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStopped(activity: Activity) {
                if (activity !== a) return
                saved = null; editing = null
                app.unregisterActivityLifecycleCallbacks(this)
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    /** Yes / No for each habit (tap the chosen one again to leave it out), Save and "None of these ›". [picks] is changed as you tap. */
    internal fun answers(ui: GymUi, parent: LinearLayout, habits: List<Habits.Habit>, picks: MutableMap<String, Boolean>, extra: Pair<String, () -> Unit>? = null, onSave: (Map<String, Boolean>) -> Unit) {
        val a = ui.a
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        parent.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        fun draw() {
            box.removeAllViews()
            for (h in habits) {
                val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(8), 0, 0) }
                r.addView(TextView(a).apply { text = h.name; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY) },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                for ((label, v) in listOf("Yes" to true, "No" to false)) {
                    val chip = ui.chip(label, picks[h.id] == v) { if (picks[h.id] == v) picks.remove(h.id) else picks[h.id] = v; draw() }
                    chip.contentDescription = "${h.name}: $label" + if (picks[h.id] == v) ", chosen" else ""
                    chip.minWidth = ui.dp(56); chip.minHeight = ui.dp(CardLines.TAP_DP)
                    r.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(8) })
                }
                box.addView(r)
            }
            val b = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            ui.button(b, "Save", primary = true, enabled = picks.isNotEmpty()) { onSave(picks.toMap()) }
                .layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            fun link(t: String, f: () -> Unit) = b.addView(TextView(a).apply {
                text = t; setTextColor(GymColors.LINK); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY_S); gravity = Gravity.CENTER_VERTICAL
                minHeight = ui.dp(CardLines.TAP_DP); setPadding(ui.dp(14), 0, ui.dp(4), 0); setOnClickListener { f() }
            })
            link("None of these ›") { onSave(Habits.none(habits)) }
            if (extra != null) link(extra.first, extra.second)
            box.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(12) })
        }
        draw()
    }

    // ---------------------------------------------------------------- Recovery

    fun recoveryLink(a: Activity, col: LinearLayout) {
        if (!HabitsStore.on(a)) return
        CardLines.add(a, col, "Habits: what goes with what", listOf(CardLines.Action("Open ›") { open(a) })).setOnClickListener { open(a) }
    }

    // ---------------------------------------------------------------- Settings

    const val SETTINGS_SUB = "A few yes or no taps each morning"

    fun settingsViews(a: Activity): List<View> {
        val ui = GymUi(a)
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        // the last removal, for Undo: what it said, the state before it, the habit
        var undo: Triple<String, Habits.State, String>? = null

        fun draw() {
            box.removeAllViews()
            val s = HabitsStore.load(a)
            val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val words = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            ui.text(words, "Daily habits", Ui.HEAD)
            ui.text(words, "Each morning, tap what was true yesterday. After some weeks, see your sleep, HRV and resting HR on yes days against no days.", Ui.NOTE, GymColors.DIM, top = 2)
            r.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(Switch(a).apply {
                isChecked = s.on; contentDescription = "Daily habits"
                setOnCheckedChangeListener { _, on -> reset(); undo = null; HabitsStore.save(a, HabitsStore.load(a).copy(on = on)); draw() }
            })
            box.addView(r)
            if (!s.on) {
                if (s.days.isNotEmpty()) ui.text(box, "Off. Your old answers are kept.", Ui.NOTE, GymColors.DIM, top = 6)
                return
            }
            undo?.let { (msg, before, id) -> undoLine(ui, box, msg) {
                HabitsStore.save(a, Habits.undoRemove(HabitsStore.load(a), before, id)); undo = null; draw()
            } }
            fun commit(c: Habits.Change) {
                val st = c.state
                if (st == null) ui.toast(c.error ?: "Not changed") else { undo = null; HabitsStore.save(a, st); draw() }
            }
            ui.text(box, "You choose the list", Ui.HEAD, bold = true, top = 14)
            val f = FlowRow(a, ui.dp(6))
            box.addView(f, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) })
            for (h in Habits.choices(s)) f.addView(ui.chip(h.name, h.active) {
                if (!h.active) commit(Habits.pick(HabitsStore.load(a), h.id))
                else menu(a, h, Habits.hasAnswers(HabitsStore.load(a), h.id),
                    rename = { askName(a, "Rename ${h.name}", h.name) { n -> commit(Habits.rename(HabitsStore.load(a), h.id, n)) } },
                    remove = { delete ->
                        val before = HabitsStore.load(a)
                        val had = Habits.hasAnswers(before, h.id)
                        HabitsStore.save(a, Habits.remove(before, h.id, delete))
                        undo = Triple("Removed ${h.name}" + if (!had) "" else if (delete) " and its answers" else ". Old answers kept", before, h.id)
                        draw()
                    })
            })
            f.addView(ui.chip("+ Add", false) {
                if (Habits.active(HabitsStore.load(a)).size >= Habits.MAX) ui.toast(Habits.FULL)
                else askName(a, "Add a habit", "") { n -> commit(Habits.add(HabitsStore.load(a), n, System.currentTimeMillis())) }
            })
            ui.text(box, "Tap one to add it. Tap it again to rename or remove it.", Ui.NOTE, GymColors.DIM, top = 8)
            ui.text(box, "Up to ${Habits.MAX}, so it stays quick. Stays on this phone and in your backup.", Ui.NOTE, GymColors.DIM, top = 4)
            ui.text(box, "Skipped days are left out, never counted as No.", Ui.NOTE, GymColors.DIM, top = 4)
            ui.text(box, "What goes with what ›", Ui.BODY, GymColors.LINK, top = 10).setOnClickListener { open(a) }
        }
        draw()
        return listOf(box)
    }

    internal fun undoLine(ui: GymUi, parent: LinearLayout, msg: String, onUndo: () -> Unit) {
        val r = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(8), 0, 0) }
        r.addView(TextView(ui.a).apply { text = msg; textSize = Ui.BODY_S; setTextColor(GymColors.DIM) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(ui.a).apply {
            text = "Undo"; textSize = Ui.BODY; setTextColor(GymColors.LINK); gravity = Gravity.CENTER_VERTICAL; minHeight = ui.dp(CardLines.TAP_DP)
            setPadding(ui.dp(12), 0, ui.dp(4), 0); setOnClickListener { onUndo() }
        })
        parent.addView(r)
    }

    private fun menu(a: Activity, h: Habits.Habit, answered: Boolean, rename: () -> Unit, remove: (Boolean) -> Unit) {
        val items = if (answered) arrayOf("Rename", "Remove, keep old answers", "Remove and delete its answers") else arrayOf("Rename", "Remove")
        AlertDialog.Builder(a).setTitle(h.name)
            .setItems(items) { _, i -> if (i == 0) rename() else remove(i == 2) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun askName(a: Activity, title: String, now: String, onName: (String) -> Unit) {
        val ui = GymUi(a)
        val et = EditText(a).apply {
            filters = arrayOf(InputFilter.LengthFilter(Habits.MAX_NAME)); isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setText(now); setSelection(text.length); hint = "Short name, e.g. Nap"
        }
        val box = LinearLayout(a).apply { setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0); addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        AlertDialog.Builder(a).setTitle(title).setView(box)
            .setPositiveButton("Save") { _, _ -> onName(et.text.toString()) }
            .setNegativeButton("Cancel", null).show()
    }
}

/**
 * Recovery › Habits: for each habit the average sleep, HRV and resting HR (intervals.icu's values, from the app's own copy) after yes days
 * against no days, and the last 7 days to fill in or correct.
 */
class HabitsActivity : Activity() {
    private lateinit var col: LinearLayout
    private lateinit var ui: GymUi
    /** The day being filled in, and its taps so far. */
    private var editing: Pair<LocalDate, MutableMap<String, Boolean>>? = null
    /** The last corrected day and its answers before. */
    private var undo: Pair<LocalDate, Map<String, Boolean>>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col)
        setContentView(sv)
    }

    override fun onResume() {
        super.onResume()
        render()   // the list may have changed in Settings
    }

    private fun settings() = startActivity(Intent(this, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_OPEN, "habits"))

    private fun nights(): Map<LocalDate, Habits.Night> = Prefs.snapshot(this)?.days.orEmpty().mapNotNull { d ->
        runCatching { LocalDate.parse(d.date) }.getOrNull()?.let { it to Habits.Night(d.sleepSecs, d.hrv, d.rhr) }
    }.toMap()

    private fun render() {
        col.removeAllViews()
        ui.header(col, "What goes with what", "Recovery › Habits, last ${Habits.DAYS} days")
        val s = HabitsStore.load(this)
        val active = Habits.active(s)
        if (!s.on || active.isEmpty()) {
            val c = ui.card(col)
            ui.text(c, if (s.on) "No habits picked yet." else "Daily habits are off.")
            ui.text(c, "Settings › Daily habits ›", Ui.BODY, GymColors.LINK, top = 8).setOnClickListener { settings() }
            return
        }
        val today = LocalDate.now()
        val nights = nights()
        for (h in active) habitCard(Habits.compare(h, s, nights, today))

        val c = ui.card(col)
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(cell("A link, not a cause", GymColors.TEXT, Ui.LEAD, start = true, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val info = TextView(this).apply { text = Habits.INFO; setTextColor(GymColors.DIM); textSize = Ui.NOTE; setPadding(0, ui.dp(8), 0, 0); visibility = View.GONE }
        head.addView(TextView(this).apply {
            text = "ⓘ"; setTextColor(GymColors.FAINT); textSize = Ui.HEAD; contentDescription = "Explain"; gravity = Gravity.CENTER
            minWidth = ui.dp(CardLines.TAP_DP); minHeight = ui.dp(CardLines.TAP_DP)
            setOnClickListener { info.visibility = if (info.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        })
        c.addView(head)
        ui.text(c, "Hard training days and travel can be behind it too.", Ui.BODY_S, GymColors.DIM, top = 2)
        ui.text(c, "Sleep, HRV and resting HR are intervals.icu's numbers.", Ui.BODY_S, GymColors.DIM, top = 2)
        c.addView(info)

        week(s, active, today)
        ui.text(col, "Change the list: Settings › Daily habits ›", Ui.BODY_S, GymColors.LINK, top = 4).setOnClickListener { settings() }
    }

    private fun cell(t: String, color: Int, sp: Float, start: Boolean = false, bold: Boolean = false) = TextView(this).apply {
        text = t; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); gravity = if (start) Gravity.START else Gravity.END
        if (bold) typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }

    private fun line(parent: LinearLayout, cells: List<TextView>, top: Int) {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(top), 0, 0) }
        cells.forEachIndexed { i, t -> r.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, if (i == 0) 1.4f else 1f)) }
        parent.addView(r)
    }

    private fun habitCard(r: Habits.Result) {
        val c = ui.card(col)
        val few = Habits.tooFew(r)
        if (few != null) {
            ui.text(c, "${r.habit.name} · ${r.yes} yes, ${r.no} no", Ui.HEAD, bold = true)
            ui.text(c, few, Ui.BODY_S, GymColors.DIM, top = 4)
            return
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(cell(r.habit.name, GymColors.TEXT, Ui.LEAD, start = true, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(cell(Habits.countText(r), GymColors.DIM, Ui.BODY_S))
        c.addView(head)
        line(c, listOf(cell("", GymColors.DIM, Ui.SMALL, start = true), cell("Yes days", GymColors.DIM, Ui.SMALL), cell("No days", GymColors.DIM, Ui.SMALL)), 6)
        for (row in r.rows) {
            val color = when (row.tone) {
                Habits.Tone.NEUTRAL -> GymColors.TEXT
                Habits.Tone.BETTER -> GymColors.GOOD
                Habits.Tone.WORSE -> GymColors.WARN
                Habits.Tone.MUCH_WORSE -> GymColors.BAD
            }
            line(c, listOf(cell(row.measure.label, GymColors.DIM, Ui.BODY, start = true),
                cell(row.yes?.let { row.measure.text(it) } ?: "–", color, Ui.BODY, bold = true),
                cell(row.no?.let { row.measure.text(it) } ?: "–", GymColors.TEXT, Ui.BODY)), 6)
        }
    }

    /** The last 7 days: tap one to fill it in or correct it. */
    private fun week(s: Habits.State, active: List<Habits.Habit>, today: LocalDate) {
        val c = ui.card(col)
        ui.text(c, "Last ${Habits.EDIT_DAYS} days", Ui.LEAD, bold = true)
        ui.text(c, "Tap a day to fill it in or correct it.", Ui.BODY_S, GymColors.DIM, top = 2)
        undo?.let { (d, before) -> HabitsUi.undoLine(ui, c, "Changed ${BusyStore.dayLabel(d)}") { store(d, before); undo = null; render() } }
        for (d in Habits.editable(today)) {
            val ans = Habits.answers(s, d)
            val open = editing?.takeIf { it.first == d }
            val name = BusyStore.dayLabel(d) + if (d == today.minusDays(1)) " (yesterday)" else ""
            val t = ui.text(c, "$name · ${Habits.dayText(active, ans)}", Ui.BODY, if (ans.isEmpty()) GymColors.DIM else GymColors.TEXT)
            t.minHeight = ui.dp(CardLines.TAP_DP); t.gravity = Gravity.CENTER_VERTICAL
            t.setOnClickListener { editing = if (open != null) null else d to ans.toMutableMap(); render() }
            if (open != null) HabitsUi.answers(ui, c, active, open.second, if (ans.isEmpty()) null else "Clear" to { change(d, ans, emptyMap()) }) { change(d, ans, it) }
        }
    }

    private fun store(d: LocalDate, picks: Map<String, Boolean>) = HabitsStore.save(this, Habits.setDay(HabitsStore.load(this), d, picks))

    private fun change(d: LocalDate, before: Map<String, Boolean>, picks: Map<String, Boolean>) {
        store(d, picks)
        undo = if (picks == before) null else d to before
        editing = null
        render()
    }
}
