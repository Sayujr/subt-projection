package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt

/** Your races from the intervals.icu calendar with what each means for the plan (weeks for a faster session, taper), and adding one you know. */
class RacesActivity : Activity() {
    companion object {
        const val EXTRA_ADD = "add"
        fun open(ctx: Context, add: Boolean = false) = ctx.startActivity(Intent(ctx, RacesActivity::class.java).putExtra(EXTRA_ADD, add).apply { if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        private val FULL = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH)
        private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
        private const val OTHER = 4

        /** Asks before a race is written; says exactly what goes on the calendar. */
        fun confirm(a: Activity, d: RaceAdd.Draft, today: LocalDate, yes: (RaceAdd.Draft) -> Unit) {
            RaceAdd.problem(d, today)?.let { GymUi(a).toast(it); return }
            val m = d.distanceM!!
            AlertDialog.Builder(a).setTitle("Add this race to intervals.icu?")
                .setMessage("${d.name.trim()}\n${d.date.format(FULL)} at ${RaceInfo.hm(d.startMin)}\n" + String.format(Locale.US, "%.1f mi (%.1f km)", m / RaceAdd.MILE, m / 1000) + " · ${d.priority} race\n" +
                    RaceAdd.description(d).let { if (it.isEmpty()) "" else it + "\n" } + "\nOne new event. Your taper starts ${XFactor.Aim(d.date, d.name, d.priority).taperFrom.format(DAY)}. No other session changes. Undo for ${UndoWindow.DAYS} days.")
                .setPositiveButton("Add") { _, _ -> yes(d) }.setNegativeButton("Cancel", null).show()
        }
    }

    private lateinit var ui: GymUi
    private lateinit var col: LinearLayout
    private var adding = false
    private var busy = false
    private var status: String? = null
    private var name = ""; private var date: LocalDate? = null; private var startMin = 8 * 60
    private var dist = -1; private var other = ""; private var priority = "A"; private var price = ""; private var link = ""; private var place = ""
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, k -> if (k == "snapshot" && !adding) runOnUiThread { if (!isFinishing) render() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col); setContentView(sv)
        adding = intent?.getBooleanExtra(EXTRA_ADD, false) == true
        savedInstanceState?.getStringArrayList("form")?.let { f -> runCatching {
            adding = f[0] == "1"; name = f[1]; date = f[2].takeIf { it.isNotEmpty() }?.let { LocalDate.parse(it) }; startMin = f[3].toInt(); dist = f[4].toInt()
            other = f[5]; priority = f[6]; price = f[7]; link = f[8]; place = f[9]
        } }
        render()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putStringArrayList("form", arrayListOf(if (adding) "1" else "0", name, date?.toString().orEmpty(), "$startMin", "$dist", other, priority, price, link, place))
    }

    override fun onResume() { super.onResume(); getSharedPreferences("training_widget", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(listener); if (!adding) render() }
    override fun onPause() { getSharedPreferences("training_widget", MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(listener); super.onPause() }

    private fun hm(m: Int) = String.format(Locale.US, "%02d:%02d", m / 60, m % 60)
    private fun away(d: LocalDate, today: LocalDate): String = ChronoUnit.DAYS.between(today, d).let { n -> when { n == 0L -> "today"; n == 1L -> "tomorrow"; n < 14 -> "in $n days"; else -> "${n / 7} weeks away" } }

    private fun render() {
        col.removeAllViews()
        val today = LocalDate.now()
        ui.header(col, "Races", "From your intervals.icu calendar")
        val s = Prefs.snapshot(this)
        val races = s?.races.orEmpty().filter { it.date >= today.toString() }.sortedBy { it.date }
        if (races.isEmpty()) {
            val c = ui.card(col)
            ui.text(c, if (s == null) "Loading…" else "No race on your calendar", 16f, bold = true)
            ui.text(c, "Add one and the app counts down to it, plans the taper, and shows which weeks suit a faster session.", 13.5f, GymColors.DIM, top = 4)
        }
        if (!adding) TestData.next(this, today)?.let { p -> runCatching { TestActivity.card(ui, col, p, today) { if (!isFinishing && !adding) render() } }.onFailure { DebugLog.error("races test card", it) } }
        for (r in races) race(r, s!!, today)
        val u = RaceAdd.undoable(this)
        if (status != null || u != null) {
            val c = ui.card(col)
            status?.let { ui.text(c, it, 13.5f, GymColors.DIM) }
            if (u != null) ui.button(c, "Undo adding ${u.label.take(30)}", enabled = !busy) { write("Undoing…") { RaceAdd.undo(applicationContext, u) } }
        }
        if (adding) form(today) else ui.button(col, "+ Add a race I know", primary = false) { adding = true; status = null; render() }
        if (!adding) ui.button(col, "Find a race ›", primary = races.isEmpty()) { RaceFindActivity.open(this) }
        if (!adding) runCatching {
            val redraw = { if (!isFinishing && !adding) render() }
            col.addView(android.view.View(this), LinearLayout.LayoutParams(1, ui.dp(12)))
            RacePriceUi.watch(this, ui, col, redraw); RacePriceUi.near(this, ui, col, redraw)
        }.onFailure { DebugLog.error("race prices", it) }
        val st = RaceInfo.start(this)
        val sc = ui.card(col).also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(12) }
        ui.label(sc, "Start point for drives", "Used for the distance and drive time to each race. A school or shop near you is enough. It stays on this phone, out of backups, and goes only to the map services that work out the drive.")
        ui.text(sc, st?.label ?: "Not set", 15f, if (st == null) GymColors.DIM else GymColors.TEXT, top = 2)
        ui.smallButtons(sc, listOfNotNull(Triple(if (st == null) "Set it ›" else "Change ›", false) { RaceInfoUi.askStart(this) { render() } },
            if (st == null) null else Triple("Remove", false) { RaceInfo.saveStart(this, null); RaceInfoUi.mem.clear(); render() }))
    }

    private fun race(r: Race, s: Snapshot, today: LocalDate) {
        val d = runCatching { LocalDate.parse(r.date) }.getOrNull() ?: return
        val aim = XFactor.Aim(d, r.name, r.category.removePrefix("RACE_"))
        val c = ui.card(col)
        ui.text(c, r.name, 17f, bold = true)
        val time = r.startLocal?.drop(11)?.take(5)?.takeIf { it.length == 5 && it != "00:00" }
        ui.text(c, listOfNotNull("${aim.priority} race", d.format(FULL) + (time?.let { " $it" } ?: ""), away(d, today)).joinToString(" · "), 13.5f, GymColors.DIM, top = 2)
        r.distanceM?.let { m -> ui.row(c, "Distance", String.format(Locale.US, "%.1f mi (%.1f km)", m / RaceAdd.MILE, m / 1000)) }
        ui.row(c, "Fitness on the day", if (r.projCtl != null) "about ${r.projCtl.roundToInt()} · Form ${r.projForm?.let { FormCalc.fmt(it) } ?: "–"}" else "from about ${d.minusWeeks(12).format(DAY)}",
            sub = if (r.projCtl == null) "Your plan is read about 12 weeks ahead" else null)
        val from = aim.from
        if (from != null) ui.row(c, "Weeks for a faster session", if (today.isAfter(aim.to)) "done" else "${maxOf(from, today).format(DAY)} to ${aim.to.format(DAY)}")
        if (aim.taperDays > 0) ui.row(c, "Taper", if (!today.isBefore(aim.taperFrom)) "now" else "from ${aim.taperFrom.format(DAY)}")
        RaceAdd.entry(r.notes)?.let { ui.row(c, "Entry", it) }
        if (daysClose(s, d)) ui.text(c, "Your plan has a test or another race within a week of it.", 13f, GymColors.WARN, top = 6)
        val l = ArrayList<Triple<String, Boolean, () -> Unit>>()
        l += Triple("Course, weather, cost, travel ›", false) { startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "RACE").putExtra(MainActivity.EXTRA_RACE, r.date)) }
        RaceAdd.link(r.notes)?.let { u -> l += Triple("Sign-up ↗", false) { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) }.onFailure { ui.toast("No app to open that link") } } }
        ui.smallButtons(c, l)
    }

    private fun daysClose(s: Snapshot, d: LocalDate): Boolean = s.races.any { o -> o.date != d.toString() && runCatching { Math.abs(ChronoUnit.DAYS.between(LocalDate.parse(o.date), d)) <= 7 }.getOrDefault(false) } ||
        PlannerStore.data(this)?.events.orEmpty().any { !it.race && it.date != d && Math.abs(ChronoUnit.DAYS.between(it.date, d)) <= 7 && Regex("""\bTT\b|time trial""", RegexOption.IGNORE_CASE).containsMatchIn(it.name) }

    // ---------------------------------------------------------------- adding one

    private fun field(parent: LinearLayout, hint: String, value: String, type: Int, set: (String) -> Unit) {
        parent.addView(EditText(this).apply {
            setText(value); this.hint = hint; setTextColor(GymColors.TEXT); setHintTextColor(GymColors.FAINT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); setSingleLine(); inputType = type
            setBackgroundResource(R.drawable.input_bg); setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(e: android.text.Editable?) = set(e?.toString().orEmpty())
                override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) })
    }

    private fun form(today: LocalDate) {
        val c = ui.card(col)
        ui.label(c, "Add a race", "It becomes one race event in intervals.icu. A is your main goal (14-day taper), B matters (10 days), C is a tune-up (5 days). The price and link are kept in the event's description.")
        field(c, "Name", name, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS) { name = it }
        ui.button(c, date?.format(FULL) ?: "Pick the date") {
            val x = date ?: today.plusWeeks(12)
            DatePickerDialog(this, { _, y, m, dd -> date = LocalDate.of(y, m + 1, dd); render() }, x.year, x.monthValue - 1, x.dayOfMonth).apply {
                datePicker.minDate = today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                datePicker.maxDate = today.plusDays(365).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            }.show()
        }
        ui.button(c, "Start ${hm(startMin)}") { TimePickerDialog(this, { _, h, m -> startMin = h * 60 + m; render() }, startMin / 60, startMin % 60, true).show() }
        val names = RaceAdd.DISTANCES.map { it.first } + "Other"
        for (row in names.indices.chunked(3)) ui.chipRow(c, row.map { i -> ui.chip(names[i], i == dist) { dist = i; render() } })
        if (dist == OTHER) field(c, "Distance in miles", other, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL) { other = it }
        ui.chipRow(c, listOf("A" to "A · main goal", "B" to "B", "C" to "C · tune-up").map { (p, t) -> ui.chip(t, p == priority) { priority = p; render() } })
        field(c, "Town or start address (optional)", place, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS) { place = it }
        field(c, "Price, e.g. \$95 (optional)", price, InputType.TYPE_CLASS_TEXT) { price = it }
        field(c, "Sign-up link (optional)", link, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI) { link = it }
        status?.let { ui.text(c, it, 13.5f, GymColors.WARN, top = 8) }
        ui.button(c, if (busy) "Saving…" else "Save to intervals.icu", primary = true, enabled = !busy) { ask(today) }
        ui.button(c, "Cancel") { adding = false; status = null; render() }
    }

    private fun ask(today: LocalDate) {
        val d = date ?: run { ui.toast("Pick the date"); return }
        val m = if (dist == OTHER) other.replace(',', '.').toDoubleOrNull()?.let { it * RaceAdd.MILE } else RaceAdd.DISTANCES.getOrNull(dist)?.second
        val draft = RaceAdd.Draft(name, d, startMin, m, priority, price, link, place)
        confirm(this, draft, today) { _ -> write("Saving…") { RaceAdd.save(applicationContext, draft).also { runOnUiThread { adding = false; name = ""; date = null; dist = -1; other = ""; price = ""; link = ""; place = "" } } } }
    }

    private fun write(doing: String, f: () -> String) {
        if (busy) return
        busy = true; status = doing; render()
        Thread {
            val r = runCatching(f)
            runOnUiThread {
                busy = false
                status = r.getOrElse { "Couldn't do that: ${ErrText.shown("RacesActivity", it)}" }
                if (!isFinishing) render()
            }
        }.start()
    }
}
