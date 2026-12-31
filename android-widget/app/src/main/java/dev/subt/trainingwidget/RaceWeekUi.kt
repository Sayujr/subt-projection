package dev.subt.trainingwidget

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Race week on the Race page, under the race's header ([RaceWeek] decides which cards): this week's sessions, race morning, carbs and
 * the checklist, then the start weather, your power plan (beside the course, [RaceCourse]) and the timeline; from the evening before those
 * three come first, with the buttons, then the checklist.
 * Nothing is written to intervals.icu; what you enter stays in [RaceWeekStore]. A card that fails is left out, never the page.
 */
object RaceWeekUi {
    fun add(a: Activity, col: LinearLayout, race: Race) {
        runCatching {
            val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            RaceWeekSection(a, box, race).draw()
            if (box.childCount > 0) col.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }.onFailure { DebugLog.error("race week", it) }
    }

    /** The race whose checklist is being edited ([RaceWeek.key]). */
    internal var editing: String? = null

    /** The last removal or split, until something else changes: [prev] is everything as it was, [text] what the line says. */
    internal class Undo(val key: String, val card: RaceWeek.Card, val text: String, val prev: RaceWeek.State)
    internal var undo: Undo? = null

    /** Mechanics' saved data has been read once on a background thread (the file is big), so reading it again is free. */
    @Volatile internal var gearReady = false

    /** Reads the entries again and redraws the cards on screen (held by the cards themselves, so it goes with them). */
    internal var live: java.lang.ref.WeakReference<() -> Unit>? = null

    /** A course that was picked while the page may have been redrawn: saved into what is stored now. Main thread. */
    internal fun setCourse(ctx: Context, r: Race, c: RaceWeek.Course) {
        undo = null
        RaceWeekStore.save(ctx, r, RaceWeekStore.load(ctx, r).copy(course = c))
        live?.get()?.invoke()
        RaceInfoUi.live?.get()?.invoke()
    }

    /** The course picker, for the race page's Course card. */
    internal fun pickCourse(a: Activity, r: Race) {
        val keep = live
        RaceWeekSection(a, LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }, r).pickCourse()
        live = keep
    }
}

private class RaceWeekSection(private val a: Activity, private val box: LinearLayout, private val race: Race) {
    private val ui = GymUi(a)
    private val date = LocalDate.parse(race.date)
    private val key = RaceWeek.key(race)
    private var st = RaceWeekStore.load(a, race)
    private var weatherAsked = false
    private var gearAsked = false
    private val reload: () -> Unit = { st = RaceWeekStore.load(a, race); redraw() }

    init { RaceWeekUi.live = java.lang.ref.WeakReference(reload) }

    private fun dp(v: Int) = ui.dp(v)

    /** Redraws only these cards, so the page keeps its place. */
    fun draw() {
        box.removeAllViews()
        val show = RaceWeek.show(date, race.category, LocalDateTime.now(), st.open)
        if (show == RaceWeek.Show.LINK) {
            link(box, "Show race week ›", top = 2) { change(st.copy(open = true)) }.setPadding(dp(4), dp(4), dp(4), dp(14))
            return
        }
        for (c in RaceWeek.cards(show)) {
            val n = box.childCount
            runCatching {
                when (c) {
                    RaceWeek.Card.WEEK -> week()
                    RaceWeek.Card.MORNING -> morning()
                    RaceWeek.Card.CARBS -> carbs()
                    RaceWeek.Card.CHECKLIST -> checklist()
                    RaceWeek.Card.WEATHER -> weather()
                    RaceWeek.Card.PLAN -> plan()
                    RaceWeek.Card.TIMELINE -> timeline()
                    RaceWeek.Card.BUTTONS -> buttons()
                }
            }.onFailure {
                while (box.childCount > n) box.removeViewAt(box.childCount - 1)
                DebugLog.error("race week: ${c.name.lowercase()} card", it)
            }
        }
        if (show != RaceWeek.Show.NONE && st.open) link(box, "Hide race week", GymColors.DIM) { change(st.copy(open = false)) }.setPadding(dp(4), 0, dp(4), dp(14))
    }

    private fun redraw() { if (!a.isFinishing) runCatching { draw() }.onFailure { DebugLog.error("race week", it) } }

    /** Keeps [n] and redraws; [removed] is set for a removal, so the card offers Undo. */
    private fun change(n: RaceWeek.State, removed: Pair<RaceWeek.Card, String>? = null) =
        changeWith(n, removed?.let { RaceWeekUi.Undo(key, it.first, "Removed “${it.second.take(40)}”", st) })

    private fun changeWith(n: RaceWeek.State, undo: RaceWeekUi.Undo?) {
        RaceWeekUi.undo = undo
        st = n
        RaceWeekStore.save(a, race, n)
        redraw()
    }

    private fun undoLine(c: LinearLayout, card: RaceWeek.Card) {
        val u = RaceWeekUi.undo?.takeIf { it.key == key && it.card == card } ?: return
        val r = line(c, 8)
        r.addView(tv("${u.text} · ", 13f, GymColors.DIM))
        r.addView(tv("Undo", 13f, GymColors.LINK).apply { setPadding(dp(4), dp(4), dp(12), dp(4)); setOnClickListener { change(u.prev) } })
    }

    // ---------------------------------------------------------------- small pieces

    private fun tv(t: CharSequence, sp: Float, color: Int, bold: Boolean = false) = TextView(a).apply {
        text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun line(parent: LinearLayout, top: Int = 0): LinearLayout {
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(top), 0, 0) }
        parent.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return r
    }

    private fun wide() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

    private fun link(parent: LinearLayout, t: String, color: Int = GymColors.LINK, top: Int = 8, onClick: () -> Unit): TextView =
        ui.text(parent, t, 13f, color, top = top).apply { setPadding(0, dp(top), 0, dp(4)); setOnClickListener { onClick() } }

    /** The card's title, with a link on the right. */
    private fun head(c: LinearLayout, title: String, right: String? = null, onRight: () -> Unit = {}) {
        val r = line(c)
        r.addView(tv(title, Ui.LEAD, GymColors.TEXT, true), wide())
        if (right != null) r.addView(tv(right, 12.5f, GymColors.LINK).apply { setPadding(dp(10), dp(4), 0, dp(4)); setOnClickListener { onRight() } })
    }

    private fun dayName(d: LocalDate) = d.format(DateTimeFormatter.ofPattern("EEE", Locale.getDefault()))
    private fun dayFull(d: LocalDate) = d.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()))

    private fun field(parent: LinearLayout, label: String, value: String, type: Int): EditText {
        parent.addView(tv(label, 12.5f, GymColors.DIM).apply { setPadding(0, dp(8), 0, 0) })
        return EditText(a).apply { inputType = type; setTextColor(GymColors.TEXT); setText(value); contentDescription = label }.also { parent.addView(it) }
    }

    private fun form(): LinearLayout = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(4), dp(20), 0) }

    /** A dialog that stays open until [save] returns null (else it shows the reason). */
    private fun ask(title: String, v: View, removeLabel: String? = null, onRemove: () -> Unit = {}, save: () -> String?) {
        val b = AlertDialog.Builder(a).setTitle(title).setView(ScrollView(a).apply { addView(v) })
            .setPositiveButton("Save", null).setNegativeButton("Cancel", null)
        if (removeLabel != null) b.setNeutralButton(removeLabel) { _, _ -> onRemove() }
        val dlg = b.create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener { val e = save(); if (e == null) dlg.dismiss() else ui.toast(e) }
        }
        dlg.show()
    }

    private val number = InputType.TYPE_CLASS_NUMBER
    private val decimal = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
    private val words = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES

    // ---------------------------------------------------------------- this week

    private fun week() {
        val s = Prefs.snapshot(a) ?: return
        val today = LocalDate.now()
        val rows = RaceWeek.weekRows(date, today, runCatching { LocalDate.parse(s.today) }.getOrDefault(today), RunWindows.weekRuns(a))
        if (rows.isEmpty()) return
        val c = ui.card(box)
        head(c, "This week")
        for (r in rows) {
            val v = line(c).apply { setPadding(0, dp(7), 0, dp(7)) }
            val dim = r.past || r.allDone
            v.addView(tv(dayName(r.date), 13.5f, GymColors.DIM), LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.WRAP_CONTENT))
            v.addView(tv(r.text, Ui.BODY, if (dim) GymColors.DIM else GymColors.TEXT, !dim), wide())
            if (r.right.isNotEmpty()) v.addView(tv(r.right, 13f, GymColors.GOOD).apply { setPadding(dp(8), 0, 0, 0) })
            val open = r.sessions.filter { (it.status == WorkoutStatus.DONE && it.activityId != null) || DayRemove.removable(it) }
            if (open.isNotEmpty()) v.setOnClickListener { openDay(r.date, open) }
        }
    }

    /** One session: its page (done) or its sheet (planned); several: pick which first. */
    private fun openDay(d: LocalDate, l: List<Workout>) {
        fun open(w: Workout) {
            val id = w.activityId
            if (w.status == WorkoutStatus.DONE && id != null) WorkoutActivity.open(a, id, w.name) else SessionSheet.show(a, w) { box.post { redraw() } }
        }
        if (l.size == 1) { open(l[0]); return }
        AlertDialog.Builder(a).setTitle(dayFull(d)).setItems(l.map { it.name }.toTypedArray()) { _, i -> open(l[i]) }.setNegativeButton("Cancel", null).show()
    }

    // ---------------------------------------------------------------- race morning

    /** The same values as the header and the checkpoints: the end of the day before, as intervals.icu projects it. */
    private fun morning() {
        val s = Prefs.snapshot(a) ?: return
        val eve = (s.days + s.proj).firstOrNull { it.date == date.minusDays(1).toString() }
        val c = ui.card(box)
        head(c, "Race morning, from intervals.icu")
        val r = line(c, 8)
        for ((label, value, color) in listOf(
            Triple("Fitness", eve?.ctl?.roundToInt()?.toString() ?: "–", FormColors.FITNESS),
            Triple("Fatigue", eve?.atl?.roundToInt()?.toString() ?: "–", FormColors.FATIGUE),
            Triple("Form", eve?.let { FormCalc.fmt(it.form) } ?: "–", eve?.let { FormZone.of(it.form).color } ?: GymColors.DIM),
        )) r.addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(tv(label, 13f, GymColors.DIM))
            addView(tv(value, 26f, color, true))
        }, wide())
        ui.text(c, if (eve != null) "If you follow the plan above" else "Not in your intervals.icu data yet", 13f, GymColors.DIM, top = 6)
    }

    // ---------------------------------------------------------------- carbs

    private fun carbs() {
        val s = Prefs.snapshot(a) ?: return
        val target = st.carbs
        val bars = RaceWeek.bars(date, LocalDate.now(), s.days, target)
        val c = ui.card(box)
        if (target != null) head(c, "Carbs", "your target ${target.grams} g · Change") { editCarbs() } else head(c, "Carbs", "Set your target ›") { editCarbs() }
        val v = CarbBars(a, bars, RaceWeek.barTop(bars, target), bars.map { dayName(it.date) })
        ui.addView(c, v, dp(150), top = 8)
        Scrubber.attach(v) { x, _ ->
            val i = v.indexAt(x)
            val b = bars.getOrNull(i) ?: return@attach null
            val lines = arrayListOf(Scrubber.Line(dayFull(b.date)), Scrubber.Line(b.grams?.let { "${it.roundToInt()} g carbs" } ?: "nothing logged", GymColors.LINK))
            b.target?.let { lines += Scrubber.Line("your target $it g", GymColors.WARN) }
            val food = FoodStore.get(a, b.date)?.food != null
            Scrubber.Info(v.centerOf(i), emptyList(), lines, if (food) ({ FoodActivity.openDay(a, b.date) }) else null)
        }
        if (bars.all { it.grams == null }) ui.text(c, "No carbs in intervals.icu for these days yet", 12.5f, GymColors.FAINT, top = 4)
        undoLine(c, RaceWeek.Card.CARBS)
    }

    private fun editCarbs() {
        val f = form()
        val et = field(f, "Grams a day", st.carbs?.grams?.toString() ?: "", number)
        f.addView(tv("On these days", 12.5f, GymColors.DIM).apply { setPadding(0, dp(12), 0, dp(4)) })
        val on = st.carbs?.daysBefore ?: RaceWeek.DEFAULT_CARB_DAYS
        val boxes = RaceWeek.days(date, LocalDate.now()).map { d ->
            val n = RaceWeek.daysBefore(date, d)
            n to CheckBox(a).apply { text = dayFull(d); setTextColor(GymColors.TEXT); isChecked = n in on }.also { f.addView(it) }
        }
        ask("Your carb target", f, if (st.carbs != null) "Remove" else null, { change(st.copy(carbs = null), RaceWeek.Card.CARBS to "your carb target") }) {
            val g = RaceWeek.parseCarbs(et.text.toString())
            val days = boxes.filter { it.second.isChecked }.map { it.first }.toSet()
            when {
                g == null -> "Type grams a day, up to ${RaceWeek.MAX_CARBS}"
                days.isEmpty() -> "Pick at least one day"
                else -> { change(st.copy(carbs = RaceWeek.Carbs(g, days))); null }
            }
        }
    }

    // ---------------------------------------------------------------- checklist

    private fun checklist() {
        val edit = RaceWeekUi.editing == key
        val items = st.list
        val c = ui.card(box)
        head(c, "Checklist", if (edit) "Done" else "Edit") { RaceWeekUi.editing = if (edit) null else key; redraw() }
        val gear = gear()
        for (i in items) {
            val r = line(c).apply { setPadding(0, dp(3), 0, dp(3)); minimumHeight = dp(38) }
            if (edit) {
                r.addView(tv(i.shown, Ui.BODY, GymColors.TEXT).apply { setPadding(0, dp(8), 0, dp(8)); setOnClickListener { rename(i) } }, wide())
                fun small(t: String, what: String, color: Int, run: () -> Unit) = r.addView(tv(t, 17f, color).apply {
                    gravity = Gravity.CENTER; setPadding(dp(11), dp(7), dp(11), dp(7)); contentDescription = "$what ${i.text}"; setOnClickListener { run() }
                })
                small("↑", "Move up", GymColors.DIM) { change(st.copy(items = RaceWeek.move(items, i.id, -1))) }
                small("↓", "Move down", GymColors.DIM) { change(st.copy(items = RaceWeek.move(items, i.id, 1))) }
                small("✕", "Remove", GymColors.BAD) { change(st.copy(items = RaceWeek.remove(items, i.id)), RaceWeek.Card.CHECKLIST to i.text) }
                continue
            }
            val tick = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(34)
                contentDescription = "${i.shown}, ${if (i.done) "done" else "not done"}"
                setOnClickListener { change(st.copy(items = RaceWeek.tick(items, i.id))) }
            }
            tick.addView(tv(if (i.done) "✓" else "", 13f, 0xFF0A140E.toInt(), true).apply {
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    cornerRadius = dp(5).toFloat(); setColor(if (i.done) GymColors.GOOD else 0xFF171A21.toInt())
                    setStroke(dp(1), if (i.done) GymColors.GOOD else 0xFF5A606E.toInt())
                }
            }, LinearLayout.LayoutParams(dp(20), dp(20)))
            tick.addView(tv(i.shown, Ui.BODY, if (i.done) GymColors.DIM else GymColors.TEXT).apply { setPadding(dp(12), 0, 0, 0) }, wide())
            r.addView(tick, wide())
            fun side(t: String, color: Int, run: () -> Unit) =
                r.addView(tv(t, 12.5f, color).apply { setPadding(dp(10), dp(8), 0, dp(8)); setOnClickListener { run() } })
            when (i.kind) {
                RaceWeek.Kind.SHOES -> {
                    val km = i.gearId?.let { gear?.gearKm?.get(it) }
                    if (gear != null && gear.gear.isNotEmpty()) side(km?.let { RaceWeek.shoeMiles(it) } ?: if (i.gearId == null) "Pick ›" else "Change ›",
                        if (km != null) GymColors.DIM else GymColors.LINK) { pickShoes(i, gear) }
                }
                RaceWeek.Kind.COURSE -> if (RaceWeekStore.courseFile(a, st) != null) side("Send ›", GymColors.LINK) { send() } else side("Pick a course ›", GymColors.LINK) { pickCourse() }
                RaceWeek.Kind.PLAIN -> Unit
            }
        }
        undoLine(c, RaceWeek.Card.CHECKLIST)
        if (edit) link(c, "+ Add") {
            val f = form(); val et = field(f, "What to bring or do", "", words)
            ask("Add to the checklist", f) { val t = et.text.toString(); if (t.isBlank()) "Type something first" else { change(st.copy(items = RaceWeek.add(items, t))); null } }
        }
    }

    private fun rename(i: RaceWeek.Item) {
        val f = form(); val et = field(f, "Text", i.text, words)
        ask("Change", f) { val t = et.text.toString(); if (t.isBlank()) "Type something first" else { change(st.copy(items = RaceWeek.rename(st.list, i.id, t))); null } }
    }

    /** The gear Mechanics saved (read off the main thread the first time), or null while reading or without any. */
    private fun gear(): MechStore.Data? {
        if (RaceWeekUi.gearReady) return MechStore.load(a)
        if (!gearAsked) {
            gearAsked = true
            val app = a.applicationContext
            Thread {
                val d = runCatching { MechStore.load(app) }.getOrNull()
                a.runOnUiThread { if (d != null) { RaceWeekUi.gearReady = true; redraw() } }
            }.start()
        }
        return null
    }

    /** Your pairs: the ones run in lately first, then the rest by name. */
    private fun pickShoes(i: RaceWeek.Item, d: MechStore.Data) {
        val last = HashMap<String, String>()
        for (r in d.runs) r.gearId?.let { g -> if (r.date > (last[g] ?: "")) last[g] = r.date }
        val ids = d.gear.keys.sortedWith(compareByDescending<String> { last[it] ?: "" }.thenBy { d.gear[it] ?: "" })
        fun put(id: String?) = change(st.copy(items = st.list.map { if (it.id == i.id) it.copy(gearId = id, gearName = id?.let { g -> d.gear[g] }) else it }))
        AlertDialog.Builder(a).setTitle("Race shoes")
            .setItems(ids.map { g -> (d.gear[g] ?: "") + (d.gearKm[g]?.let { " · ${RaceWeek.shoeMiles(it)}" } ?: "") }.toTypedArray()) { _, k -> put(ids[k]) }
            .setNeutralButton("No pair") { _, _ -> put(null) }.setNegativeButton("Cancel", null).show()
    }

    // ---------------------------------------------------------------- start time and weather

    /** Yours, else the race event's own. */
    private fun startMin(): Int? = st.startMin ?: Prefs.snapshot(a)?.let { s ->
        (s.workouts + s.week + s.ahead).firstOrNull { it.date == race.date && (if (race.eventId != null) it.eventId == race.eventId else it.name == race.name) }
    }?.let { RaceWeek.eventStart(it.startLocal) }

    private fun pickStart() {
        val m = startMin() ?: (9 * 60)
        TimePickerDialog(a, { _, h, mi -> change(st.copy(startMin = h * 60 + mi)) }, m / 60, m % 60, true).show()
    }

    private fun weather() {
        val start = startMin()
        val c = ui.card(box)
        if (start == null) {
            head(c, "Start time and weather")
            link(c, "Set your start time ›") { pickStart() }
            return
        }
        head(c, "Start ${RaceWeek.hhmm(start)} · weather at your start", "Change") { pickStart() }
        if (!weatherAsked) { weatherAsked = true; RunWindows.autoRefresh(a) { redraw() } }
        val place = RwStore.loadFor(a, date)
        val lat = place.lat; val lon = place.lon
        if (lat == null || lon == null) { ui.text(c, "Set your location in Settings › Run windows to see the weather here", 13f, GymColors.DIM, top = 8); return }
        val stop = TravelStore.stopFor(a, date)
        val zone = stop?.zone?.let { z -> runCatching { ZoneId.of(z) }.getOrNull() } ?: ZoneId.systemDefault()
        val hours = RunWindows.hoursAt(a, lat, lon)
        val at = RaceWeek.weather(hours ?: emptyList(), date, start, zone)
        if (at.none { it.hour != null }) ui.text(c, if (hours == null) "No forecast loaded yet" else "The forecast doesn't reach your start yet", 13f, GymColors.DIM, top = 8)
        else {
            val r = line(c, 8)
            for (w in at) r.addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                addView(tv(w.label, 13f, GymColors.DIM))
                val t = w.hour?.temp
                val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
                row.addView(tv(t?.let { Fmt.tempF(it) } ?: "–", 24f, GymColors.TEXT, true))
                if (t != null) row.addView(tv("${t.roundToInt()}°C", 13f, GymColors.DIM).apply { setPadding(dp(6), 0, 0, dp(4)) })
                addView(row)
            }, wide())
            if (at.any { it.hour == null }) ui.text(c, "– : the forecast doesn't reach that far yet", 12.5f, GymColors.FAINT, top = 4)
            at[0].hour?.let { h ->
                val parts = listOfNotNull(h.wind?.let { "Wind ${Fmt.wind(it)}" }, "rain ${h.rainPct.roundToInt()}%")
                ui.text(c, parts.joinToString(" · ").replaceFirstChar { it.uppercase() }, 13f, GymColors.DIM, top = 6)
                PhaseNotify.goodRaceWeather(h.temp, h.feels, h.rainPct, h.wind)?.let { ui.text(c, it.substringBefore(","), Ui.BODY, GymColors.GOOD, top = 4) }
            }
        }
        ui.text(c, "Weather for: " + placeName(stop, place), 12.5f, GymColors.FAINT, top = 6)
    }

    private fun placeName(stop: Travel.Stop?, place: RwSettings): String {
        val stay = runCatching { Stays.forDate(a, date) }.getOrNull()
        return when {
            stay?.source == Stay.Source.LIVE -> "your live location"
            stay != null && stop != null -> "your stay in ${Travel.splitCity(stop.city).first}"
            stay != null -> "your stay"
            stop != null -> "${Travel.splitCity(stop.city).first} (city centre)"
            else -> "your usual place" + place.place.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        }
    }

    // ---------------------------------------------------------------- power plan

    private fun plan() {
        val f = RaceWeekStore.courseFile(a, st)
        val loaded = f?.let { RaceCourseStore.cached(it) }
        val n = box.childCount
        // the plan works without the course card
        if (f != null) runCatching { course(f, loaded) }.onFailure {
            while (box.childCount > n) box.removeViewAt(box.childCount - 1)
            DebugLog.error("race week: course card", it)
        }
        val p = loaded?.profile?.takeIf { it.heights != RaceCourse.Heights.NONE }
        val climbs = p?.climbs ?: emptyList()
        val big = RaceCourse.bigOne(climbs)
        val c = ui.card(box)
        fun climbLine(k: RaceCourse.Climb, parent: LinearLayout) = ui.text(parent, k.text + if (k == big) ", the big one" else "", 13f, if (k == big) GymColors.WARN else GymColors.DIM)
            .apply { setPadding(0, dp(5), 0, dp(5)); setOnClickListener { climbSheet(k) } }
        val title = if (p != null) "Your plan and its climbs" else "Power plan"
        if (st.plan.isEmpty()) { head(c, title); link(c, "Add your power plan ›") { editPart(null) } }
        else {
            head(c, title, if (p != null) "Change" else "set by you · Change") { changePlan() }
            for (s in st.plan) {
                val v = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(9), 0, dp(3)); setOnClickListener { editPart(s) } }
                val r = line(v)
                r.addView(tv(s.miles, 15f, GymColors.TEXT), wide())
                val short = s.note?.takeIf { it.length <= 16 }
                r.addView(tv(s.watts + (short?.let { ", $it" } ?: ""), 15f, if (s.filled) GymColors.GOOD else GymColors.LINK, true).apply { gravity = Gravity.END })
                v.addView(tv(listOfNotNull(s.km, s.hrCap?.let { "HR under $it" }, s.note.takeIf { short == null }).joinToString(" · "), 12.5f, GymColors.DIM))
                c.addView(v)
                if (p != null) {
                    val l = RaceCourse.climbsIn(st.plan, s, climbs)
                    if (l.isEmpty()) ui.text(c, "No real climb", 13f, GymColors.DIM, top = 2) else l.forEach { climbLine(it, c) }
                }
            }
        }
        if (p != null) {
            val rest = RaceCourse.climbsOutside(st.plan, climbs)
            if (rest.isNotEmpty()) {
                ui.text(c, if (st.plan.isEmpty()) "Climbs on the course" else "Climbs outside your plan", 13f, GymColors.DIM, top = 10)
                rest.forEach { climbLine(it, c) }
            } else if (st.plan.isEmpty() && climbs.isEmpty()) ui.text(c, "No real climb on the course", 13f, GymColors.DIM, top = 6)
        }
        if (f == null) {
            val r = line(c, 6)
            r.addView(tv("Pick a course ›", 13f, GymColors.LINK).apply { setPadding(0, dp(4), dp(8), dp(4)); setOnClickListener { pickCourse() } })
            r.addView(tv("to see its climbs here", 13f, GymColors.DIM), wide())
        }
        undoLine(c, RaceWeek.Card.PLAN)
        RaceWeekStore.wattsonTarget(a, race)?.let { w ->
            val t = "Wattson's race target: $w W"
            if (date == LocalDate.now()) link(c, "$t ›") { WattsonPreRunActivity.open(a, race.eventId) } else ui.text(c, t, 13f, GymColors.DIM, top = 8)
        }
        if (f != null) {
            val k = RaceCourse.toSplit(st.plan, climbs)
            val r = line(box)
            if (k != null) pill(r, "Split at the climb", true) { split(k) }
            pill(r, "Change course ›", false) { pickCourse() }
            val t = if (k != null) "“Split at the climb” adds an empty segment for ${k.miles.replaceFirst("Mile", "miles")}. You type the watts. The app never suggests them." else ""
            ui.text(box, t, 12.5f, GymColors.DIM).setPadding(dp(6), dp(6), dp(6), dp(12))
        }
    }

    // ---------------------------------------------------------------- the course

    private fun course(f: File, loaded: RaceCourseStore.Loaded?) {
        val c = ui.card(box)
        val r = line(c)
        r.addView(tv("Course", Ui.LEAD, GymColors.TEXT, true))
        if (loaded == null) {
            ui.text(c, "Reading the course…", 13f, GymColors.DIM, top = 6)
            RaceCourseStore.load(a, f) { RaceWeekUi.live?.get()?.invoke() }
            return
        }
        val p = loaded.profile
        if (p == null) { ui.text(c, "This course has no route line the app can read. Pick another.", 13f, GymColors.WARN, top = 6); return }
        val has = p.heights != RaceCourse.Heights.NONE
        if (has) {
            val note = tv(RaceCourse.note(p.heights), 12.5f, GymColors.DIM).apply { setPadding(0, dp(6), 0, 0); visibility = View.GONE }
            r.addView(tv("ⓘ", 15f, GymColors.FAINT).apply {
                setPadding(dp(8), dp(2), dp(8), dp(2)); contentDescription = "Explain"
                setOnClickListener { note.visibility = if (note.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
            })
            c.addView(note)
        }
        r.addView(tv(RaceCourse.sizeText(p.totalM, st.course?.climbM ?: p.upM), 12.5f, GymColors.DIM).apply { gravity = Gravity.END }, wide())
        RaceCourse.mismatch(p.totalM, RaceCourse.raceM(race))?.let { ui.text(c, it, 13f, GymColors.WARN, top = 6) }
        if (!has) {
            ui.text(c, "This course has no height data", 13f, GymColors.DIM, top = 6)
            link(c, "Look for map heights again ›", top = 2) { RaceCourseStore.forget(f); redraw() }
            return
        }
        val v = RaceCourseView(a, p, st.plan)
        ui.addView(c, v, dp(190), top = 6)
        Scrubber.attach(v) { x, _ ->
            val i = v.indexAt(x)
            val lines = RaceCourse.scrub(p, st.plan, i).mapIndexed { n, (t, w) -> Scrubber.Line(t, if (w) GymColors.GOOD else if (n == 0) Scrubber.WHITE else GymColors.LINK) }
            val k = p.climbAt(p.pts[i].d)
            Scrubber.Info(v.xAt(i), listOf(Scrubber.Dot(v.yAt(i), GymColors.LINK)), lines, k?.let { { climbSheet(it) } })
        }
        ui.text(c, if (RaceCourse.changes(st.plan, p.totalMi).isEmpty()) "Slide for details." else "Green lines: where your plan changes. Slide for details.", 12.5f, GymColors.DIM, top = 4)
    }

    /** One climb: where, how much, how steep, and your own plan there. */
    private fun climbSheet(k: RaceCourse.Climb) {
        val f = form()
        for ((label, value) in listOf("Where" to k.where, "Climb" to RouteProfile.ftM(k.gainM), "Average slope" to k.slope, "Your plan here" to RaceCourse.planHere(st.plan, k))) {
            val r = line(f, 10)
            r.addView(tv(label, 14f, GymColors.DIM).apply { setPadding(0, 0, dp(10), 0) })
            r.addView(tv(value, 14f, GymColors.TEXT, true).apply { gravity = Gravity.END }, wide())
        }
        val b = AlertDialog.Builder(a).setTitle(k.miles).setView(ScrollView(a).apply { addView(f) }).setNegativeButton("Close", null)
        val here = RaceCourse.partsOf(st.plan, k).firstOrNull { !it.filled }
        if (here != null) b.setPositiveButton("Set watts") { _, _ -> editPart(here) }
        else if (RaceCourse.split(st.plan, k) != null) b.setPositiveButton("Split at the climb") { _, _ -> split(k) }
        b.show()
    }

    private fun split(k: RaceCourse.Climb) {
        val n = RaceCourse.split(st.plan, k) ?: return
        changeWith(st.copy(plan = n), RaceWeekUi.Undo(key, RaceWeek.Card.PLAN, "Split at ${k.miles.replaceFirst("Mile", "mile")}", st))
    }

    private fun changePlan() {
        val l = st.plan
        AlertDialog.Builder(a).setTitle("Your power plan")
            .setItems((l.map { "${it.miles} · ${it.watts}" } + "+ Add a part").toTypedArray()) { _, i -> editPart(l.getOrNull(i)) }
            .setNegativeButton("Close", null).show()
    }

    private fun editPart(old: RaceWeek.Segment?) {
        val f = form()
        val from = field(f, "From mile", old?.let { RaceWeek.num(it.fromMi) } ?: "", decimal)
        val to = field(f, "To mile", old?.let { RaceWeek.num(it.toMi) } ?: "", decimal)
        val lo = field(f, "Watts, low", old?.loW?.toString() ?: "", number)
        val hi = field(f, "Watts, high (empty: one number)", old?.takeIf { it.hiW != it.loW }?.hiW?.toString() ?: "", number)
        val hr = field(f, "Heart rate under (optional)", old?.hrCap?.toString() ?: "", number)
        val note = field(f, "Note (optional)", old?.note ?: "", InputType.TYPE_CLASS_TEXT)
        val others = st.plan.filter { it != old }
        ask(if (old == null) "Add a part" else "Change this part", f, if (old != null) "Remove" else null,
            { change(st.copy(plan = others), RaceWeek.Card.PLAN to (old?.miles ?: "")) }) {
            val r = RaceWeek.check(from.text.toString(), to.text.toString(), lo.text.toString(), hi.text.toString(), hr.text.toString(), note.text.toString(), others, emptyOk = old != null && !old.filled)
            r.segment?.let { change(st.copy(plan = (others + it).sortedBy { s -> s.fromMi })) }
            r.error
        }
    }

    // ---------------------------------------------------------------- timeline

    private fun timeline() {
        val c = ui.card(box)
        head(c, "Timeline", "Add") { editTime(null) }
        for (t in RaceWeek.timeline(st.times, startMin())) {
            val r = line(c).apply { setPadding(0, dp(7), 0, dp(7)) }
            val isStart = t.id == RaceWeek.START_ID
            r.addView(tv(if (t.min < 0) "–:–" else RaceWeek.hhmm(t.min), 13.5f, GymColors.DIM), LinearLayout.LayoutParams(dp(72), ViewGroup.LayoutParams.WRAP_CONTENT))
            r.addView(tv(t.text, Ui.BODY, GymColors.TEXT), wide())
            r.setOnClickListener { if (isStart) pickStart() else editTime(t) }
        }
        undoLine(c, RaceWeek.Card.TIMELINE)
    }

    private fun editTime(old: RaceWeek.TimeRow?) {
        var min = old?.min
        val f = form()
        val time = ui.chip(min?.let { RaceWeek.hhmm(it) } ?: "Pick a time", false) {}
        time.setOnClickListener {
            val m = min ?: startMin() ?: (9 * 60)
            TimePickerDialog(a, { _, h, mi -> min = h * 60 + mi; time.text = RaceWeek.hhmm(h * 60 + mi) }, m / 60, m % 60, true).show()
        }
        f.addView(time, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        val et = field(f, "What", old?.text ?: "", words)
        ask(if (old == null) "Add to the timeline" else "Change", f, if (old != null) "Remove" else null,
            { change(st.copy(times = st.times.filter { it.id != old?.id }), RaceWeek.Card.TIMELINE to (old?.text ?: "")) }) {
            val m = min; val t = et.text.toString()
            when { m == null -> "Pick a time"; t.isBlank() -> "Type something first"; else -> { change(st.copy(times = RaceWeek.putTime(st.times, old?.id, m, t))); null } }
        }
    }

    // ---------------------------------------------------------------- buttons

    private fun pill(r: LinearLayout, t: String, primary: Boolean, enabled: Boolean = true, onClick: () -> Unit) = r.addView(tv(t, Ui.BODY, when {
        !enabled -> GymColors.FAINT; primary -> 0xFF0B0E13.toInt(); else -> GymColors.TEXT
    }, true).apply {
        gravity = Gravity.CENTER; maxLines = 1; setPadding(dp(8), dp(11), dp(8), dp(11))
        background = GradientDrawable().apply {
            cornerRadius = dp(22).toFloat()
            if (primary && enabled) setColor(GymColors.GOOD) else { setColor(0xFF171A21.toInt()); setStroke(dp(1), 0xFF3A404D.toInt()) }
        }
        if (enabled) setOnClickListener { onClick() }
    }, wide().apply { marginStart = dp(3); marginEnd = dp(3) })

    private fun buttons() {
        val raceDay = date == LocalDate.now()
        val r = line(box)
        // the pre-run screen always takes today's run, so on the evening before it would start the wrong one
        pill(r, "Start with Wattson", true, raceDay) { WattsonPreRunActivity.open(a, race.eventId) }
        val has = RaceWeekStore.courseFile(a, st) != null
        if (has) pill(r, "Send to watch", false) { send() } else pill(r, "Pick a course ›", false) { pickCourse() }
        val below = line(box).apply { setPadding(dp(6), dp(6), dp(6), dp(12)) }
        below.addView(tv(if (raceDay) "" else "Wattson opens on race day", 12.5f, GymColors.FAINT), wide())
        if (has) below.addView(tv("${st.course?.title.orEmpty().take(24)} · Change", 12.5f, GymColors.LINK).apply { setPadding(dp(8), 0, 0, 0); setOnClickListener { pickCourse() } })
    }

    /** A route on this phone, one of your Strava routes, a GPX file, or the Routes screen. */
    fun pickCourse() {
        val app = a.applicationContext
        Thread {
            val l = runCatching { RaceWeekStore.courses(app) }.getOrDefault(emptyList())
            a.runOnUiThread {
                if (a.isFinishing) return@runOnUiThread
                val more = listOf<Pair<String, () -> Unit>>(
                    "My Strava routes ›" to { pickStrava() }, "A GPX file ›" to { RaceCourseStore.pickFile(a, race) },
                    "Open Routes ›" to { a.startActivity(RoutesActivity.intent(a).putExtra(RoutesActivity.EXTRA_LIVE, true)) })
                AlertDialog.Builder(a).setTitle("Course for ${RacePhases.short(race.name, 30)}")
                    .setItems((l.map { it.first } + more.map { it.first }).toTypedArray()) { _, i ->
                        val p = l.getOrNull(i)
                        if (p == null) more[i - l.size].second() else keep(p.first, null) { p.second }
                    }.setNegativeButton("Cancel", null).show()
            }
        }.start()
    }

    /** Your own Strava routes (read only); the one you pick is downloaded and kept with the climb Strava lists for it. */
    private fun pickStrava() {
        val app = a.applicationContext
        if (!RouteApis.stravaConfigured(app) || !RouteApis.stravaConnected(app)) { StravaRoutesActivity.open(a); return }
        ui.toast("Loading your Strava routes…")
        Thread {
            val res = runCatching { StravaRoutes.routes(app) }.getOrElse { StravaRoutes.Res.Err("Couldn't load your routes: ${ErrText.shown("race week strava routes", it)}") }
            a.runOnUiThread {
                if (a.isFinishing) return@runOnUiThread
                when (res) {
                    is StravaRoutes.Res.Err -> { ui.toast(res.msg); if (res.reconnect) StravaRoutesActivity.open(a) }
                    is StravaRoutes.Res.Ok -> {
                        val l = res.v
                        if (l.isEmpty()) ui.toast("No routes on your Strava account yet")
                        else AlertDialog.Builder(a).setTitle("My Strava routes").setItems(l.map { "${it.name}\n${StravaCore.line(it)}" }.toTypedArray()) { _, i ->
                            ui.toast("Downloading the route…")
                            keep(l[i].name, l[i].climbM) {
                                when (val g = StravaRoutes.downloadGpx(app, l[i].id)) { is StravaRoutes.Res.Ok -> g.v; is StravaRoutes.Res.Err -> throw RaceGpx.Bad(g.msg) }
                            }
                        }.setNegativeButton("Cancel", null).show()
                    }
                }
            }
        }.start()
    }

    /** Copies the route [file] gives (off the main thread) as this race's course. */
    private fun keep(title: String, climbM: Double?, file: () -> File) {
        val app = a.applicationContext
        Thread {
            val r = runCatching { RaceWeekStore.keepCourse(app, race, title, file(), climbM) }
            a.runOnUiThread {
                r.onSuccess { RaceWeekUi.setCourse(app, race, it) }.onFailure { e ->
                    if (!a.isFinishing) ui.toast(if (e is RaceGpx.Bad) e.message.orEmpty() else "Couldn't keep that route: ${ErrText.shown("race week course", e)}")
                }
            }
        }.start()
    }

    /** The app's own route share (Garmin Connect saves it as a course). */
    private fun send() {
        val f = RaceWeekStore.courseFile(a, st) ?: return pickCourse()
        val title = st.course?.title ?: race.name
        Thread {
            val pts = runCatching { NavGpx.parse(f.readText()).pts }.getOrDefault(emptyList())
            a.runOnUiThread {
                if (a.isFinishing) return@runOnUiThread
                if (pts.size < 2) ui.toast("That route has no track. Pick another.")
                else RouteMapActivity.sendToWatch(a, title, pts.map { LL(it.lat, it.lon) }, pts.map { it.ele })
            }
        }.start()
    }
}

/** Carbs a day as bars in a track; the days your target covers are outlined, with a dashed line at the target when a day goes over it. */
@SuppressLint("ViewConstructor")
private class CarbBars(ctx: Context, private val bars: List<RaceWeek.Bar>, private val top: Double, private val names: List<String>) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d; color = GymColors.WARN }
    private val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d; color = GymColors.WARN; pathEffect = DashPathEffect(floatArrayOf(4 * d, 3 * d), 0f) }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 12f * d }

    init {
        contentDescription = "Carbs per day: " + bars.indices.joinToString(", ") { "${names[it]} ${bars[it].grams?.roundToInt()?.let { g -> "$g grams" } ?: "nothing"}" }
    }

    private fun slot() = width.toFloat() / bars.size.coerceAtLeast(1)
    fun indexAt(x: Float): Int = if (bars.isEmpty()) 0 else (x / slot()).toInt().coerceIn(0, bars.size - 1)
    fun centerOf(i: Int): Float = (i + 0.5f) * slot()

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val y0 = 20 * d; val y1 = height - 22 * d
        val half = minOf(slot() * 0.34f, 24 * d); val rad = 6 * d
        bars.forEachIndexed { i, b ->
            val x = centerOf(i)
            val track = RectF(x - half, y0, x + half, y1)
            fill.color = 0xFF171A21.toInt(); c.drawRoundRect(track, rad, rad, fill)
            b.grams?.let { g ->
                val y = (y1 - (y1 - y0) * (g / top).toFloat().coerceIn(0f, 1f)).coerceAtMost(y1 - 2 * d)
                fill.color = GymColors.LINK; c.drawRoundRect(RectF(x - half, y, x + half, y1), rad, rad, fill)
                txt.color = GymColors.DIM; c.drawText(g.roundToInt().toString(), x, y - 5 * d, txt)
            }
            b.target?.let { t ->
                c.drawRoundRect(track, rad, rad, edge)
                val y = y1 - (y1 - y0) * (t / top).toFloat()
                if (y > y0 + d) c.drawLine(x - half, y, x + half, y, dash)
            }
            txt.color = if (b.target != null) GymColors.WARN else GymColors.DIM
            c.drawText(names[i], x, height - 5 * d, txt)
        }
    }
}
