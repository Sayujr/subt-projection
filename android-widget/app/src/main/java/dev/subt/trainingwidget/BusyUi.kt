package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.TextStyle
import java.util.Locale

/** The "Busy today" line / card (Today, below the run window; the travel home, at the bottom) and opening the Busy times screen. */
object BusyUi {
    fun open(ctx: Context, date: LocalDate = LocalDate.now()) = ctx.startActivity(
        Intent(ctx, BusyActivity::class.java).putExtra(BusyActivity.EXTRA_DATE, date.toString())
            .apply { if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) },
    )

    /** None: one quiet line "Busy today: none · + Add". Some: "17:35–19:00 Evening · run ends by 17:15 or starts after 19:15" and "+ Add ›". */
    fun todayCard(a: Activity, col: LinearLayout) {
        val ui = GymUi(a)
        val blocks = BusyStore.blocksOn(a, LocalDate.now())
        if (blocks.isEmpty()) {
            val r = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(ui.dp(4), ui.dp(2), ui.dp(4), ui.dp(10))
                setOnClickListener { open(a) }
            }
            r.addView(TextView(a).apply { text = "Busy today: none · "; textSize = 13f; setTextColor(GymColors.FAINT) })
            r.addView(TextView(a).apply { text = "+ Add"; textSize = 13f; setTextColor(GymColors.LINK); setPadding(0, ui.dp(4), ui.dp(8), ui.dp(4)) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            col.addView(r)
            return
        }
        val c = ui.card(col)
        c.setOnClickListener { open(a) }
        val top = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(TextView(a).apply { text = "BUSY TODAY"; letterSpacing = 0.08f; setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(TextView(a).apply { text = "+ Add ›"; setTextColor(GymColors.LINK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) })
        c.addView(top)
        BusyTimes.todayLine(blocks, BusyStore.buffers(a))?.let { ui.text(c, it, 14f, GymColors.TEXT, top = 4) }
    }
}

/**
 * Busy times for one day (today unless another date is passed): today's busy times (tap to remove, Undo), the ones used before (most used
 * first, one tap adds; long-press to rename or drop from the list), a new time (start, end, name, day, repeat weekly) and the buffers.
 * Everything stays on this phone.
 */
class BusyActivity : Activity() {
    companion object {
        const val EXTRA_DATE = "busy_date"
    }

    private lateinit var col: LinearLayout
    private lateinit var ui: GymUi
    private var date: LocalDate = LocalDate.now()

    // the "New time" form, kept across redraws
    private var startMin = 17 * 60
    private var endMin = 18 * 60
    private var name = ""
    /** 0 = the day shown, 1 = the day after, 2 = [picked]. */
    private var dayPick = 0
    private var picked: LocalDate? = null
    private var repeat = false

    /** The last change, for Undo: what it said and the state before it. */
    private var undoMsg: String? = null
    private var undoState: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        date = intent?.getStringExtra(EXTRA_DATE)?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: LocalDate.now()
        val next = (LocalTime.now().hour + 1).coerceAtMost(22)
        startMin = next * 60; endMin = startMin + 60
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col)
        setContentView(sv)
        render()
    }

    override fun onResume() {
        super.onResume()
        if (::col.isInitialized) render()   // buffers may have changed in Settings
    }

    private fun dayWord(d: LocalDate): String {
        val today = LocalDate.now()
        return when (d) { today -> "today"; today.plusDays(1) -> "tomorrow"; else -> BusyStore.dayLabel(d) }
    }

    private fun weekday(d: LocalDate) = d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())

    private fun target(): LocalDate = when (dayPick) { 1 -> date.plusDays(1); 2 -> picked ?: date; else -> date }

    private fun flow(parent: LinearLayout): FlowRow {
        val f = FlowRow(this, ui.dp(6))
        parent.addView(f, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) })
        return f
    }

    private fun change(s: BusyTimes.State, msg: String) {
        val before = BusyStore.load(this)
        BusyStore.save(this, s)
        undoMsg = msg; undoState = BusyTimes.encode(before)
        BusyStore.changed(this)
        render()
    }

    private fun undo() {
        val s = undoState ?: return
        BusyStore.save(this, BusyTimes.decode(s))
        ui.toast("Undone: ${undoMsg ?: "last change"}")
        undoMsg = null; undoState = null
        BusyStore.changed(this)
        render()
    }

    private fun render() {
        col.removeAllViews()
        val state = BusyStore.load(this)
        val buf = BusyStore.buffers(this)
        ui.header(col, "Busy times · ${BusyStore.dayLabel(date)}", "Times you can't run · on this phone only")

        // the last change, with Undo
        val msg = undoMsg
        if (msg != null && undoState != null) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(4), 0, ui.dp(4), ui.dp(10)) }
            r.addView(TextView(this).apply { text = msg; textSize = 13f; setTextColor(GymColors.DIM) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(TextView(this).apply { text = "Undo"; textSize = 14f; setTextColor(GymColors.LINK); setPadding(ui.dp(12), ui.dp(6), ui.dp(4), ui.dp(6)); setOnClickListener { undo() } })
            col.addView(r)
        }

        // the day's busy times: tap to remove
        val dayCard = ui.card(col)
        val isToday = date == LocalDate.now()
        ui.label(dayCard, if (isToday) "Today" else BusyStore.dayLabel(date), right = "tap to remove")
        val entries = BusyTimes.entriesOn(state, date)
        val fromCal = CalBusy.onDay(this, date)
        if (entries.isEmpty()) ui.text(dayCard, (if (fromCal.any { !it.ignored }) "Only your calendar's times below." else "Nothing busy ${dayWord(date)}.") + " Add a time below, or tap one you used before.", 13f, GymColors.FAINT, top = 6)
        else {
            val f = flow(dayCard)
            for (e in entries) f.addView(ui.chip(e.block.label + if (e.repeats) " ↻" else "", true) { remove(state, e) })
        }
        if (entries.isNotEmpty() || fromCal.any { !it.ignored }) {
            BusyTimes.todayLine(BusyStore.blocksOn(this, date), buf)?.let { ui.text(dayCard, it.substringAfter(" · ", "").ifBlank { it }.replaceFirstChar { c -> c.uppercase() }, 13f, GymColors.DIM, top = 8) }
        }

        calendarCard(fromCal)

        // used before: one tap adds it for the day shown
        val hist = BusyTimes.sortHistory(state.history)
        val hCard = ui.card(col)
        ui.label(hCard, "Used before (most used first)", note = "Tap one to add it for ${dayWord(date)}. Long-press to rename it or take it off this list.")
        ui.text(hCard, "Tap to add for ${dayWord(date)}", 12f, GymColors.FAINT, top = 2)
        if (hist.isEmpty()) ui.text(hCard, "Times you add show up here, so next time it's one tap.", 13f, GymColors.FAINT, top = 6)
        else {
            val f = flow(hCard)
            for (h in hist) {
                val chip = ui.chip(h.block.label, false) {
                    change(BusyTimes.add(state, h.block, date, repeat = false, nowMs = System.currentTimeMillis()), "Added ${h.block.label} for ${dayWord(date)}")
                }
                chip.setOnLongClickListener { historyMenu(state, h.block); true }
                f.addView(chip)
            }
        }

        newTimeCard(state)

        // the next days that have busy times (tap one to see it)
        val coming = (1..7L).map { date.plusDays(it) }.mapNotNull { d -> (BusyTimes.entriesOn(state, d).map { it.block.label + if (it.repeats) " ↻" else "" } + CalBusy.blocksOn(this, d).map { it.label }).takeIf { it.isNotEmpty() }?.let { d to it } }
        if (coming.isNotEmpty()) {
            val c = ui.card(col)
            ui.label(c, "Next days")
            for ((d, es) in coming) {
                val tv = ui.text(c, "${BusyStore.dayLabel(d)} · " + es.joinToString(", "), 13.5f, GymColors.TEXT, top = 6)
                tv.setOnClickListener { date = d; dayPick = 0; picked = null; render() }
            }
        }

        // buffers
        val foot = ui.text(col, "Buffers: ${buf.before} min before (get ready), ${buf.after} min after · Settings › Busy times", 12.5f, GymColors.LINK, top = 4)
        foot.setOnClickListener { startActivity(Intent(this, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_OPEN, "busy")) }
        ui.text(col, "A run has to end ${buf.before} min before a busy time starts and can start ${buf.after} min after it ends. Run windows, start-by times and the widgets fit around them. Nothing is sent to intervals.icu.", 12f, GymColors.FAINT, top = 6)
    }

    /** The phone calendar's events that day: they count by themselves; a tap ignores one, another tap counts it again. */
    private fun calendarCard(l: List<CalBusy.Shown>) {
        val c = ui.card(col)
        ui.label(c, "From your phone's calendar")
        if (!CalBusy.on(this)) {
            ui.text(c, "Meetings and other timed events can count as busy by themselves. All-day events don't. Only read, and nothing leaves this phone.", 13f, GymColors.DIM, top = 4)
            ui.button(c, "Use my calendar") { CalBusy.switchOn(this) { render() } }
            return
        }
        if (l.isEmpty()) ui.text(c, "No timed events ${dayWord(date)}.", 13f, GymColors.FAINT, top = 6)
        else {
            val f = flow(c)
            for (x in l) f.addView(ui.chip(x.block.label + if (x.ignored) " · ignored" else "", !x.ignored) {
                CalBusy.setIgnored(this, x.key, !x.ignored); BusyStore.changed(this); render()
                UndoBar.show(this, if (x.ignored) "Counts as busy again" else "Ignored: runs can go there") { CalBusy.setIgnored(this, x.key, x.ignored); BusyStore.changed(this); render() }
            })
            ui.text(c, "Tap an event to ignore it. A repeating event is ignored every time.", 12f, GymColors.FAINT, top = 6)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        CalBusy.answered(this, requestCode, grantResults) { render() }
    }

    private fun remove(state: BusyTimes.State, e: BusyTimes.Entry) {
        if (!e.repeats) { change(BusyTimes.removeOn(state, e, date), "Removed ${e.block.label} for ${dayWord(date)}"); return }
        val wd = e.weekday?.getDisplayName(TextStyle.FULL, Locale.getDefault()) ?: weekday(date)
        AlertDialog.Builder(this).setTitle(e.block.label)
            .setItems(arrayOf("Remove for ${dayWord(date)} only", "Stop repeating every $wd")) { _, i ->
                if (i == 0) change(BusyTimes.removeOn(state, e, date), "Removed ${e.block.label} for ${dayWord(date)}")
                else change(BusyTimes.stopRepeat(state, e), "Stopped ${e.block.label} every $wd")
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun historyMenu(state: BusyTimes.State, b: BusyBlock) {
        AlertDialog.Builder(this).setTitle(b.label)
            .setItems(arrayOf("Rename", "Remove from this list")) { _, i ->
                if (i == 0) {
                    val et = EditText(this).apply { setText(b.name); setSelection(text.length); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES; hint = "Name (optional)" }
                    val box = LinearLayout(this).apply { setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0); addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
                    AlertDialog.Builder(this).setTitle("Rename ${BusyTimes.range(b.startMin, b.endMin)}").setView(box)
                        .setPositiveButton("Save") { _, _ -> change(BusyTimes.renameHistory(BusyStore.load(this), b, et.text.toString()), "Renamed ${b.label}") }
                        .setNegativeButton("Cancel", null).show()
                } else change(BusyTimes.removeHistory(state, b), "Took ${b.label} off the list")
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun newTimeCard(state: BusyTimes.State) {
        val c = ui.card(col)
        ui.label(c, "New time")
        // start and end
        val times = flow(c)
        times.addView(ui.chip("Start ${BusyTimes.hhmm(startMin)}", false) {
            TimePickerDialog(this, { _, h, m ->
                val len = (endMin - startMin).coerceAtLeast(15)
                startMin = h * 60 + m
                endMin = (startMin + len).coerceAtMost(23 * 60 + 59)
                render()
            }, startMin / 60, startMin % 60, true).show()
        })
        times.addView(ui.chip("End ${BusyTimes.hhmm(endMin)}", false) {
            TimePickerDialog(this, { _, h, m -> endMin = h * 60 + m; render() }, endMin / 60, endMin % 60, true).show()
        })
        // name
        val et = EditText(this).apply {
            setText(name); hint = "Name (optional), e.g. Meeting"; setTextColor(GymColors.TEXT); setHintTextColor(GymColors.FAINT)
            textSize = 14f; setBackgroundResource(R.drawable.input_bg); setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) { name = s?.toString().orEmpty() }
            })
        }
        ui.addView(c, et, top = 8)
        // days
        val isToday = date == LocalDate.now()
        val days = flow(c)
        days.addView(ui.chip(if (isToday) "Today" else BusyStore.dayLabel(date), dayPick == 0) { dayPick = 0; render() })
        days.addView(ui.chip(if (isToday) "Tomorrow" else BusyStore.dayLabel(date.plusDays(1)), dayPick == 1) { dayPick = 1; render() })
        val pk = picked
        days.addView(ui.chip(if (dayPick == 2 && pk != null) BusyStore.dayLabel(pk) else "Pick…", dayPick == 2) {
            val init = picked ?: date
            DatePickerDialog(this, { _, y, m, dd -> picked = LocalDate.of(y, m + 1, dd); dayPick = 2; render() }, init.year, init.monthValue - 1, init.dayOfMonth).show()
        })
        // repeat weekly
        val t = target()
        val cb = CheckBox(this).apply {
            text = "Repeat every ${weekday(t)} (optional)"; isChecked = repeat; setTextColor(GymColors.TEXT); textSize = 14f
            setOnCheckedChangeListener { _, v -> repeat = v }
        }
        ui.addView(c, cb, top = 6)
        ui.button(c, "Add", primary = true) {
            if (endMin <= startMin) { ui.toast("The end has to be after the start (same day)"); return@button }
            val b = BusyBlock(startMin, endMin, name.trim())
            val when_ = if (repeat) "every ${weekday(t)}" else "for ${dayWord(t)}"
            val s = BusyTimes.add(state, b, t, repeat, System.currentTimeMillis())
            name = ""; repeat = false
            change(s, "Added ${b.label} $when_")
        }
    }
}
