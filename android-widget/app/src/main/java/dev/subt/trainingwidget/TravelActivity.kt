package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/**
 * Travel mode screens: the trip (itinerary from the intervals.icu note, a paste or the share sheet; phase lengths; Focus; Home again),
 * the changes made in the build-in / travel / build-out window (each with Undo, and Undo all), and the plan-ahead flow.
 */
class TravelActivity : Activity() {
    companion object {
        const val EXTRA_MODE = "mode"
        const val MODE_TRIP = "trip"
        const val MODE_CHANGES = "changes"
        const val MODE_PLAN = "plan"
        /** Build-in plan / build-out picks / taper picks ([BuildKit]), whichever phase is on (race rules win). */
        const val MODE_PICKS = "picks"
        /** For screen tests: the calendar as if it had been read. */
        internal var given: List<BuildKit.Item>? = null

        fun intent(ctx: Context, mode: String): Intent = Intent(ctx, TravelActivity::class.java).putExtra(EXTRA_MODE, mode)

        /** Phrases that mark events another planner added for the build-in / build-out (their Undo removes only those events). */
        val BUILD_MARKS = listOf("pre-travel build-in", "post-travel build-out", "travel build-out")
        fun isBuildEvent(description: String?) = description != null && BUILD_MARKS.any { description.contains(it, ignoreCase = true) }
    }

    private lateinit var ui: GymUi
    private lateinit var col: LinearLayout
    private var mode = MODE_TRIP
    private var pasted: String? = null
    private var preview: Travel.Parsed? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col)
        setContentView(sv)
        mode = intent?.getStringExtra(EXTRA_MODE) ?: MODE_TRIP
        // A Cadence food file shared to the trip screen by mistake goes to the Food screen instead
        if (intent?.action == Intent.ACTION_SEND && FoodData.looks(intent.getStringExtra(Intent.EXTRA_TEXT))) {
            FoodActivity.openWith(this, intent.getStringExtra(Intent.EXTRA_TEXT)!!); finish(); return
        }
        if (intent?.action == Intent.ACTION_SEND) {
            mode = MODE_TRIP
            pasted = intent.getStringExtra(Intent.EXTRA_TEXT)?.take(20_000)
            pasted?.let { preview = Travel.parse(it) }
        }
        if (mode == MODE_CHANGES) loadExternal()
        if (mode == MODE_PICKS) loadPicks()
        render()
    }

    override fun onResume() {
        super.onResume()
        // back from the launcher's "Add widget" dialog: the carousel may have to fold away
        if (WidgetCatalog.takePinAsked()) col.postDelayed({ render() }, 1500)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        StayFix.onResult(this, requestCode, grantResults)
    }

    private fun render() {
        if (isFinishing || isDestroyed) return
        col.removeAllViews()
        runCatching { PreviewUi.banner(this, col) { render() } }
        runCatching {
            when (mode) {
                MODE_CHANGES -> changes()
                MODE_PLAN -> plan()
                MODE_PICKS -> picks()
                else -> trip()
            }
        }.onFailure { DebugLog.error("travel screen", it); ui.text(col, "Couldn't draw this screen: ${it.message}", 14f, GymColors.BAD) }
    }

    private fun bg(work: () -> String?, after: () -> Unit = {}) {
        Thread {
            val msg = runCatching { work() }.getOrElse { "Couldn't do it: ${ErrText.shown("TravelActivity", it)}" }
            runOnUiThread { if (msg != null) ui.toast(msg); after(); render() }
        }.start()
    }

    private fun dayLabel(d: LocalDate) = "${d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)} ${d.month.getDisplayName(TextStyle.SHORT, Locale.US)} ${d.dayOfMonth}"

    // ================================================================ trip

    private fun trip() {
        val trip = TravelStore.trip(this)
        val info = TravelStore.phase(this)
        val sub = when (info.phase) {
            TravelPhases.Phase.TRAVEL -> "Travelling · day ${info.day} of ${info.length}"
            TravelPhases.Phase.NONE -> if (trip == null) "No trip yet" else "Trip ${dayLabel(trip.start)} – ${dayLabel(trip.end)}"
            else -> TravelPhases.ticker(info) ?: ""
        }
        ui.header(col, "Travel mode", sub)
        // "Try travel mode (preview)": read-only, until midnight, never changes the saved trip
        val pv = ui.card(col)
        ui.label(pv, "Try it today", "Shows the travel view, Routes and the travel widgets as if you were at a stop today, with your real plan, load and steps. It is only a view: if you tap something that changes your data, it asks first. It switches itself off at midnight.")
        PreviewUi.button(this, ui, pv) { render() }
        // a trip saved or travel mode on: offer the travel widgets (until one is on the home screen, or "Not now" for today)
        if (trip != null && !LocalDate.now().isAfter(trip.end)) runCatching { WidgetsUi.travelCarousel(this, col) { render() } }

        if (trip != null) {
            val c = ui.card(col)
            ui.label(c, "Trip", "From ${if (trip.source == "note") "the \"${TravelStore.NOTE_NAME}\" note in intervals.icu" else "your paste"}. " +
                "Places are city level unless you set an exact stay under Trip stops; run windows and weather follow the stop you're at and go back home after.",
                right = if (trip.source == "note") "intervals.icu note" else "pasted")
            val today = LocalDate.now()
            for (s in trip.stops) {
                val range = if (s.from == s.to) dayLabel(s.from) else "${dayLabel(s.from)} – ${dayLabel(s.to)}"
                val times = listOfNotNull(s.depart?.let { "depart $it" }, s.arrive?.let { "arrive $it" }).joinToString(" · ")
                val where = if (s.located) TravelStore.zoneLabel(s) else "looking up the place…"
                ui.row(c, "${s.kind.icon} ${s.city}", range, if (s.contains(today)) GymColors.GOOD else GymColors.DIM,
                    listOf(s.kind.label, times, where).filter { it.isNotBlank() }.joinToString(" · "))
            }
            if (trip.stops.any { it.located }) ui.button(c, "📍 Routes ›") { RouteUi.open(this) }
            if (runCatching { BodyClockStore.legs(this).isNotEmpty() }.getOrDefault(false)) ui.button(c, "Time zone plan ›") { BodyClockUi.open(this) }
            if (trip.stops.any { !it.located }) ui.button(c, "Look up places again") { bg({ "Found ${TravelStore.geocodeMissing(this)} place(s)".also { TravelStore.syncLocation(this) } }) }
            // exact stay per stop (on this phone only) and "Use live location now"
            runCatching { StayUi.stopsCard(this, col, trip) { render() } }.onFailure { DebugLog.error("travel: trip stops", it) }
        }

        // phases
        val ph = ui.card(col)
        ui.label(ph, "Build-in and build-out", "Build-in: the days before the trip, banking load (more than usual is fine). Build-out: the days after, getting back to normal. " +
            "Normal Today shows only a one-line ticker with Changes ›; the streak rules below apply.")
        ui.text(ph, "Build-in (days before)", 12.5f, GymColors.FAINT, top = 4)
        ui.chipRow(ph, TravelPhases.LENGTHS.map { n -> ui.chip("$n days", TravelStore.buildIn(this) == n) { TravelStore.setBuildIn(this, n); render() } })
        ui.text(ph, "Build-out (days after)", 12.5f, GymColors.FAINT, top = 8)
        ui.chipRow(ph, TravelPhases.LENGTHS.map { n -> ui.chip("$n days", TravelStore.buildOut(this) == n) { TravelStore.setBuildOut(this, n); render() } })
        if (trip != null) ui.button(ph, "Changes in this window ›") { startActivity(intent(this, MODE_CHANGES)) }

        if (info.phase == TravelPhases.Phase.TRAVEL) {
            val f = ui.card(col)
            ui.label(f, "While travelling")
            val on = TravelStore.focusOn(this)
            ui.chipRow(f, listOf(
                ui.chip("Travel view", on) { TravelStore.setFocus(this, true); render() },
                ui.chip("Normal Today", !on) { TravelStore.setFocus(this, false); render() },
            ))
            ui.text(f, "What Today shows on your trip. Normal Today still uses your travel location, and the travel view comes back at 06:00 tomorrow.", 12f, GymColors.FAINT, top = 4)
            ui.button(f, "Plan ahead ›", primary = true) { startActivity(intent(this, MODE_PLAN)) }
            ui.button(f, "Widgets ›") { WidgetsActivity.open(this, WidgetCatalog.Group.TRAVEL.key) }
            ui.button(f, "I'm home again") {
                AlertDialog.Builder(this).setTitle("Home again?").setMessage("Travel mode ends today: run windows go back home and build-out starts." +
                    if (PlanWidgets.ids(this).any { it.first.travel }) " Travel widgets then read \"Trip over\": long-press each to remove it." else "")
                    .setPositiveButton("Yes, I'm home") { _, _ -> TravelStore.confirmHome(this); render() }.setNegativeButton("Not yet", null).show()
            }
        }

        // paste / share
        val p = ui.card(col)
        ui.label(p, "Itinerary", "One line per stop: YYYY-MM-DD[..YYYY-MM-DD] [flight|road] City, ST [family|hotel] [depart HH:MM] [arrive HH:MM] [@ street, city]. An address after @ sets your exact stay. " +
            "Lines starting with # are skipped. You can also share text to Training Today from any app. Kept on this phone only.")
        val et = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 4; gravity = Gravity.TOP or Gravity.START
            hint = "2026-01-10..2026-01-12 Springfield, IL family\n2026-01-13 road Riverton, WY"
            setTextColor(GymColors.TEXT); setHintTextColor(GymColors.FAINT); textSize = 13.5f
            setBackgroundResource(R.drawable.input_bg); setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10))
            setText(pasted ?: "")
        }
        ui.addView(p, et, top = 6)
        preview?.let { pr ->
            ui.text(p, "${pr.stops.size} stop${if (pr.stops.size == 1) "" else "s"} read" + if (pr.errors.isNotEmpty()) " · ${pr.errors.size} line(s) not read" else "", 13f,
                if (pr.errors.isEmpty() && pr.stops.isNotEmpty()) GymColors.GOOD else GymColors.WARN, top = 6)
            for (s in pr.stops.take(12)) ui.text(p, "${s.kind.icon} ${s.from}${if (s.to != s.from) "..${s.to}" else ""}  ${s.city}", 12.5f, GymColors.DIM, top = 2)
            for (e in pr.errors.take(5)) ui.text(p, "✗ $e", 12f, GymColors.BAD, top = 2)
        }
        ui.button(p, "Preview") { pasted = et.text.toString(); preview = Travel.parse(pasted ?: ""); render() }
        ui.button(p, "Use this trip", primary = true, enabled = preview?.stops?.isNotEmpty() == true) {
            val text = et.text.toString()
            val r = TravelStore.applyText(this, text, "paste")
            pasted = null; preview = null
            ui.toast("Trip saved: ${r.stops.size} stops")
            bg({ TravelStore.geocodeMissing(this); NoteStay.apply(this); TravelStore.syncLocation(this); null })
        }
        ui.button(p, "Read the \"${TravelStore.NOTE_NAME}\" note") {
            val creds = Prefs.credentials(this) ?: run { ui.toast("Connect intervals.icu first"); return@button }
            bg({ TravelStore.sync(this, creds, force = true, takeNote = true); if (TravelStore.trip(this)?.source == "note") "Trip read from intervals.icu" else "No \"${TravelStore.NOTE_NAME}\" note found" })
        }

        // streak rules
        val r = ui.card(col)
        ui.label(r, "Streaks while away")
        for (line in listOf(
            "Build-in and build-out: more load than usual (Form below the zone) doesn't break a streak.",
            "Travel days don't count and don't break a streak. Days after the trip's last date always count as usual.",
            "Too little load (above the zone) breaks it as usual.",
            "Outside these windows nothing changes.",
        )) ui.text(r, "• $line", 13f, GymColors.DIM, top = 3)

        if (trip != null) ui.button(col, "Clear the trip") {
            AlertDialog.Builder(this).setMessage("Remove the trip from this phone? Nothing in intervals.icu changes. Its note isn't read again on its own; if you edit it later, you're asked first.")
                .setPositiveButton("Clear") { _, _ -> TravelStore.clear(this); render() }.setNegativeButton("Cancel", null).show()
        }
    }

    // ================================================================ changes

    private var external: List<JSONObject>? = null
    private var externalError: String? = null

    private fun removedSp() = getSharedPreferences("travel_removed", MODE_PRIVATE)
    private fun removed(): List<JSONObject> = runCatching { JSONArray(removedSp().getString("list", "[]")).let { a -> (0 until a.length()).map { a.getJSONObject(it) } } }.getOrDefault(emptyList())
    private fun saveRemoved(l: List<JSONObject>) { removedSp().edit().putString("list", JSONArray().apply { l.forEach { put(it) } }.toString()).commit() }

    /** The trip's window, or the race's when a race phase is on today (race rules win). */
    private fun window(): Pair<LocalDate, LocalDate>? = PhaseStore.activeWindow(this)

    private fun loadExternal() {
        val w = window() ?: return
        val creds = Prefs.credentials(this) ?: return
        Thread {
            val r = runCatching { IcuApi(creds).fetchBuildEvents(w.first, w.second).filter { isBuildEvent(it.optString("description")) } }
            runOnUiThread { external = r.getOrNull(); externalError = r.exceptionOrNull()?.message; render() }
        }.start()
    }

    private val CHANGE_WHYS = setOf(FixLog.Why.PLAN_CHANGE, FixLog.Why.TRAVEL_PLAN, FixLog.Why.PROXY_WALK, FixLog.Why.GYM_ROLL,
        FixLog.Why.BUILD_IN, FixLog.Why.BUILD_OUT, FixLog.Why.TAPER)
    private val CHANGE_KINDS = setOf(FixLog.Kind.EVENT, FixLog.Kind.EVENT_CREATED, FixLog.Kind.ACTIVITY_CREATED, FixLog.Kind.EVENT_DELETED)

    private fun changes() {
        val w = window()
        val race = PhaseStore.raceInfo(this)
        ui.header(col, "Changes", w?.let { "${dayLabel(it.first)} – ${dayLabel(it.second)} · " + when {
            race != null && TravelStore.trip(this) != null -> "trip and race phases"
            race != null -> "taper, race, build-out"
            else -> "build-in, travel, build-out"
        } } ?: "No trip or race phase")
        if (w == null) { ui.text(ui.card(col), "Add a trip first (Travel mode), or plan an A / B / C race in intervals.icu.", 14f, GymColors.DIM); return }
        pickCtx()?.let { pc -> ui.button(col, "${pc.title} ›", primary = true) { startActivity(intent(this, MODE_PICKS)) } }
        val recs = FixLog.newestFirst(this).filter { it.date >= w.first.toString() && it.date <= w.second.toString() && it.why in CHANGE_WHYS && it.kind in CHANGE_KINDS }
        val open = recs.filter { it.undoable }
        val ext = external.orEmpty()
        val intro = ui.card(col)
        ui.text(intro, "What the app changed in intervals.icu in this window, and the events marked \"pre-travel build-in\" (or build-out). Undo puts back or removes only those; nothing else is touched.", 12.5f, GymColors.DIM)
        if (open.isNotEmpty() || ext.isNotEmpty()) ui.button(intro, "Undo all (${open.size + ext.size})") {
            AlertDialog.Builder(this).setTitle("Undo all ${open.size + ext.size}?")
                .setMessage("Puts back the app's changes and removes the build-in / build-out events (they can be restored here).")
                .setPositiveButton("Undo all") { _, _ -> bg({ undoAll(open, ext) }) { loadExternal() } }.setNegativeButton("Cancel", null).show()
        }

        // events another planner marked as build-in / build-out
        val ec = ui.card(col)
        ui.label(ec, "Build-in / build-out events")
        when {
            external == null && externalError == null -> ui.text(ec, if (Prefs.credentials(this) == null) "Connect intervals.icu first." else "Loading…", 13f, GymColors.FAINT, top = 4)
            externalError != null -> ui.text(ec, "Couldn't load: $externalError", 13f, GymColors.BAD, top = 4)
            ext.isEmpty() -> ui.text(ec, "None in this window.", 13f, GymColors.FAINT, top = 4)
        }
        for (e in ext) {
            val load = e.optDouble("icu_training_load", 0.0)
            ui.row(ec, e.optString("name").ifBlank { "Workout" }, e.optString("start_date_local").take(10), GymColors.DIM, if (load > 0) "load ${load.toInt()}" else null)
            ui.text(ec, "Remove", 13f, GymColors.LINK).apply {
                setPadding(0, ui.dp(2), 0, ui.dp(6))
                setOnClickListener {
                    val date = runCatching { LocalDate.parse(e.optString("start_date_local").take(10)) }.getOrNull()
                    val msg = "Removes \"${e.optString("name")}\" from intervals.icu. You can restore it here."
                    AlertDialog.Builder(this@TravelActivity).setTitle("Remove this event?")
                        .setMessage(if (date != null && load > 0) LoadImpactUi.message(this@TravelActivity, msg, LoadImpact.add(date, -load, e.optString("type", "Run"))) else msg)
                        .setPositiveButton("Remove") { _, _ -> bg({ removeExternal(listOf(e)); "Removed" }) { loadExternal() } }.setNegativeButton("Cancel", null).show()
                }
            }
        }
        val gone = removed().filter { it.optString("start_date_local").take(10).let { d -> d >= w.first.toString() && d <= w.second.toString() } }
        for (e in gone) {
            ui.row(ec, e.optString("name"), "removed", GymColors.FAINT, e.optString("start_date_local").take(10))
            ui.text(ec, "Restore", 13f, GymColors.LINK).apply {
                setPadding(0, ui.dp(2), 0, ui.dp(6))
                setOnClickListener { bg({ restoreExternal(e); "Restored" }) { loadExternal() } }
            }
        }

        // the app's own changes
        val ac = ui.card(col)
        ui.label(ac, "The app's changes")
        if (recs.isEmpty()) ui.text(ac, "None in this window.", 13f, GymColors.FAINT, top = 4)
        for (r in recs) {
            ui.row(ac, r.title.ifBlank { r.why.label }, "${r.date.takeLast(5)} · ${r.why.label}", GymColors.DIM, FixLog.describe(r))
            if (r.undone) ui.text(ac, "Undone ✓", 12.5f, GymColors.GOOD, top = 2)
            else if (r.undoable) ui.text(ac, "Undo", 13f, GymColors.LINK).apply {
                setPadding(0, ui.dp(2), 0, ui.dp(6))
                setOnClickListener { bg({ FixLog.undo(this@TravelActivity, r); Refresh.now(applicationContext, replace = true); "Undone" }) }
            }
        }
        ui.button(col, "All the app's changes ›") { startActivity(Intent(this, FixedActivity::class.java)) }
    }

    /** Removes build-in / build-out events, saving each one's full JSON first so Restore can put it back. */
    private fun removeExternal(events: List<JSONObject>) {
        val creds = Prefs.credentials(this) ?: throw IllegalStateException("Connect intervals.icu first")
        PreviewAsk.check(this)
        val api = IcuApi(creds)
        for (e in events) {
            val id = e.optLong("id")
            if (id == 0L) continue
            saveRemoved(removed().filter { it.optLong("id") != id } + e)   // saved before the delete
            api.deleteEvent(id)
            DebugLog.decision(this, "travel: build event removed by tap (${e.optString("start_date_local").take(10)})")
        }
    }

    private fun restoreExternal(e: JSONObject) {
        val creds = Prefs.credentials(this) ?: throw IllegalStateException("Connect intervals.icu first")
        PreviewAsk.check(this, undo = true)
        IcuApi(creds).restoreEvent(e)
        saveRemoved(removed().filter { it.optLong("id") != e.optLong("id") })
    }

    private fun undoAll(open: List<FixLog.Rec>, ext: List<JSONObject>): String {
        var n = 0; var failed = 0
        IcuWriteLock.hold {
            for (r0 in open) runCatching {
                // read again: undoing a dropped double puts it back under a new id, and its earlier record follows it
                val r = FixLog.all(this).firstOrNull { it.id == r0.id } ?: r0
                if (r.undoable) { FixLog.undo(this, r); n++ }
            }.onFailure { failed++ }
            runCatching { removeExternal(ext); n += ext.size }.onFailure { failed++ }
        }
        Refresh.now(applicationContext, replace = true)
        return if (failed == 0) "Undone: $n" else "Undone $n; $failed couldn't be undone (try again)"
    }

    // ================================================================ build-in / build-out / taper picks

    /** What the picks screen works on: the phase's tag, the days picks may go on ([from]..[to]), the day the impact line reads ([end]). */
    private class PickCtx(val tag: BuildKit.Tag, val title: String, val sub: String, val from: LocalDate, val to: LocalDate, val end: LocalDate,
                          val race: RacePhases.Info? = null)

    private var pickItems: List<BuildKit.Item>? = null
    private var pickError: String? = null
    private var pickPct = "61-65%"
    private val selected = LinkedHashSet<String>()
    /** Apply is running (UI thread only): the button is off and a second tap does nothing, so no pick is written twice. */
    private var applying = false

    /** Race phase first (race rules win), then the trip's build-in / build-out; null in any other phase. */
    private fun pickCtx(): PickCtx? {
        val today = LocalDate.now()
        PhaseStore.raceInfo(this)?.let { ri ->
            val r = ri.race
            val out = PhaseStore.raceBuildOut(this)
            return when (ri.stage) {
                RacePhases.Stage.TAPER -> PickCtx(BuildKit.Tag.TAPER, "Taper picks", RacePhases.ticker(ri), RacePhases.taperStart(r), r.date.minusDays(1), r.date.minusDays(1), ri)
                RacePhases.Stage.RACE_DAY -> null
                else -> {
                    val rw = RacePhases.refillWindow(r, out) ?: return PickCtx(BuildKit.Tag.BUILD_OUT, "Race build-out", RacePhases.ticker(ri), today, today, today, ri)
                    PickCtx(BuildKit.Tag.BUILD_OUT, "Race build-out", RacePhases.ticker(ri), rw.first, rw.second, rw.second, ri)
                }
            }
        }
        val t = TravelStore.trip(this) ?: return null
        val info = TravelStore.phase(this)
        return when (info.phase) {
            TravelPhases.Phase.BUILD_IN -> PickCtx(BuildKit.Tag.BUILD_IN, "Build-in plan", TravelPhases.ticker(info) ?: "", t.start.minusDays(TravelStore.buildIn(this).toLong()),
                t.start.minusDays(1), t.start.minusDays(1))
            TravelPhases.Phase.BUILD_OUT -> {
                val end = TravelPhases.window(t, today, TravelStore.buildIn(this), TravelStore.buildOut(this), TravelStore.homeOn(this)).second
                PickCtx(BuildKit.Tag.BUILD_OUT, "Build-out picks", TravelPhases.ticker(info) ?: "", today, end, end)
            }
            else -> null
        }
    }

    private fun loadPicks() {
        given?.let { pickItems = it; return }
        val pc = pickCtx() ?: return
        val creds = Prefs.credentials(this) ?: return
        val today = LocalDate.now()
        val until = maxOf(pc.to, today.plusDays(1))
        Thread {
            val r = runCatching {
                val api = IcuApi(creds)
                val pct = runCatching { SwapFlow.weekEasyPct(this, api) }.getOrDefault("61-65%")
                pct to api.fetchBuildEvents(BuildDay.monday(today), until.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.SUNDAY))).mapNotNull { BuildKit.Item.fromJson(it) }
            }
            runOnUiThread {
                r.getOrNull()?.let { pickPct = it.first; pickItems = it.second }
                pickError = r.exceptionOrNull()?.message
                render()
            }
        }.start()
    }

    private fun picks() {
        val pc = pickCtx()
        ui.header(col, pc?.title ?: "Picks", pc?.sub ?: "Not in a build-in, build-out or taper window")
        if (pc == null) {
            ui.text(ui.card(col), "Picks show in build-in (before a trip), build-out (after it), a race taper and a race build-out. " +
                "On race day there is nothing to change.", 14f, GymColors.DIM)
            return
        }
        val today = LocalDate.now()
        val taper = pc.tag == BuildKit.Tag.TAPER
        val s = Prefs.snapshot(this)
        val intro = ui.card(col)
        ui.label(intro, if (taper) "Taper · you tap to shorten" else "${pc.tag.label} · ${dayLabel(pc.from)} – ${dayLabel(pc.to)}",
            if (taper) "Shortening only on your tap: drop the app's doubles, the long run about 9 days out to 1h30, SubT reps −1/3 in race week. " +
                "Each shows the race-morning Fatigue and Form (intervals.icu's model): the value, the change in brackets. Undo is on the Changes page."
            else "One 40m easy double a week at 17:30, easy runs 15 min longer, +10' easy warm-up / cool-down on SubT days. The TT, races and the long run are never touched. " +
                "Rides and walks are only offered where your calendar has a gap. Loads are never overestimated (the week's easy load per minute, rounded down). Each line: Form and Fitness at the end of the window with that pick, the change in brackets.")
        ui.text(intro, "Pick what to change. Nothing changes until Apply.", 13f, GymColors.DIM, top = 4)

        val guard = PhaseStore.guard(this)
        if (!taper) {
            val g = ui.card(col)
            ui.label(g, "Form guard (build-in / build-out)", "intervals.icu's high-risk line is −30%. A pick that takes any day of the window below the guard turns red and asks first.")
            ui.chipRow(g, PhaseProj.GUARDS.map { v -> ui.chip(if (v == 0) "off" else "${FormCalc.fmt(v.toDouble())}", guard == v) { PhaseStore.setGuard(this, v); render() } })
            val m = ui.card(col)
            ui.label(m, "Most training in a day · walks not counted", "Runs, gym and bike count. A pick that makes a day longer than this says so in amber; you can still choose it.")
            ui.chipRow(m, BuildDay.LIMITS.map { v -> ui.chip(if (v == 0) "off" else Fmt.dur(v), PhaseStore.dayLimit(this) == v) { PhaseStore.setDayLimit(this, v); render() } })
        }
        val ri = pc.race
        if (ri != null) {
            val rc = ui.card(col)
            ui.label(rc, "Race phases", "Taper A / B / C: 14 / 10 / 5 days. Build-out days 1–3: recovery (easy 30m or off, no SubT); days 4–7: back to normal length; " +
                "days 8–14: refill picks. Taper, race and the 3 recovery days never break a streak; above the zone in build-out doesn't either. Travel + race: race rules win.")
            ui.text(rc, "Build-out after a race", 12.5f, GymColors.FAINT, top = 4)
            ui.text(rc, "Default: ${RacePhases.C_OUT} days after a C race, ${RacePhases.DEFAULT_OUT} after an A or B race. A choice here applies to every race.", 12f, GymColors.FAINT, top = 2)
            ui.chipRow(rc, RacePhases.OUT_LENGTHS.map { n -> ui.chip("$n days", RacePhases.outFor(ri.race, PhaseStore.raceBuildOut(this)) == n) { PhaseStore.setRaceBuildOut(this, n); pickItems = null; loadPicks(); render() } })
        }

        val items = pickItems
        if (items == null) {
            ui.text(ui.card(col), when { Prefs.credentials(this) == null -> "Connect intervals.icu first."; pickError != null -> "Couldn't load: $pickError"; else -> "Loading the plan from intervals.icu…" },
                14f, if (pickError != null) GymColors.BAD else GymColors.DIM)
            return
        }
        // race build-out: what the first days are for (advice only)
        if (ri != null && ri.buildOut) {
            val adv = ui.card(col)
            ui.label(adv, "Race build-out · ${ri.race.name.take(30)}")
            for (k in 1..ri.length) {
                val d = ri.race.date.plusDays(k.toLong())
                if (d.isBefore(today)) continue
                val planned = items.filter { it.isRun && it.date == d }
                if (k <= RacePhases.RECOVERY_DAYS) {
                    val hard = planned.filter { BuildKit.kind(it) == BuildKit.Kind.SUBT || BuildKit.kind(it) == BuildKit.Kind.TT || it.minutes > 30 }
                    ui.text(adv, "Day $k · ${dayLabel(d)} · recovery: easy 30m or off" + if (hard.isNotEmpty()) " · planned: ${hard.joinToString { it.name.take(20) }} (change it yourself if you like)" else "",
                        12.5f, if (hard.isNotEmpty()) GymColors.WARN else GymColors.DIM, top = 3)
                } else if (k <= RacePhases.NORMAL_UNTIL) {
                    if (k == RacePhases.RECOVERY_DAYS + 1) ui.text(adv, "Days ${RacePhases.RECOVERY_DAYS + 1}–${RacePhases.NORMAL_UNTIL} · back to normal length", 12.5f, GymColors.DIM, top = 3)
                } else {
                    ui.text(adv, "Days ${RacePhases.NORMAL_UNTIL + 1}–${ri.length} · refill: the picks below", 12.5f, GymColors.DIM, top = 3)
                    break
                }
            }
        }

        val rate = FitnessPlan.weekEasyRate(s?.week.orEmpty())
        val changed = PhaseStore.tags(this).keys
        val plan = if (taper && ri != null) BuildKit.taperPicks(items, today, ri.race, rate, changed)
            else BuildKit.buildPicks(items, today, pc.from, pc.to, rate, pickPct, pc.tag, PhaseStore.races(this, s), changed,
                s?.let { Doubles.of(it, today) }.orEmpty()) { TravelStore.isTravelling(this, it) }
        val races = PhaseStore.races(this, s); val limit = PhaseStore.dayLimit(this)
        val walked = RunStore.acts(this).values.filter { it.type == "Walk" || it.type == "Hike" }.mapNotNull { runCatching { LocalDate.parse(it.date) }.getOrNull() }.filter { !it.isAfter(today) && !it.isBefore(BuildDay.monday(today)) }.toSet()
        val extra = if (taper) null else BuildDay.plan(items, today, pc.from, pc.to, pc.tag, walked) { TravelStore.isTravelling(this, it) || BuildKit.raceBlocked(it, races) != null }
        val all = plan.picks + extra?.rides.orEmpty() + extra?.walks.orEmpty()
        val byKey = all.associateBy { it.key }
        selected.retainAll(byKey.keys.filter { byKey[it]?.applicable == true }.toSet())
        val from = maxOf(today, pc.from)
        fun chosen(extra: BuildKit.Pick? = null, without: BuildKit.Pick? = null) =
            (selected.mapNotNull { byKey[it] } + listOfNotNull(extra)).filter { it != without }.distinctBy { it.key }
        fun proj(list: List<BuildKit.Pick>) = s?.let { runCatching { PhaseProj.project(it, today, pc.end, PhaseProj.changes(list)) }.getOrNull() }
        fun line(p: PhaseProj.Proj?) = p?.let { if (taper && ri != null) PhaseProj.raceMorningLine(it, ri.race.date) else PhaseProj.endLine(it, pc.end) }
        fun over(list: List<BuildKit.Pick>): Boolean = !taper && list.any { it.load > 0 } && proj(list)?.let { PhaseProj.overGuard(it, from, pc.end, guard) } == true

        val groups = if (taper) listOf(BuildKit.Act.DROP_DOUBLE to "Doubles", BuildKit.Act.LONG_CUT to "Long run", BuildKit.Act.SUBT_REPS to "SubT reps · race week")
            else listOf(BuildKit.Act.DOUBLE to "Doubles · 1 a week", BuildKit.Act.EXTEND to "Longer easy · +${BuildKit.EXTEND_MIN}m",
                BuildKit.Act.WUCD to "SubT · +${2 * BuildKit.WUCD_EACH}' easy")
        if (plan.picks.isEmpty() && taper) ui.text(ui.card(col), "Nothing to pick in this window from what's planned in intervals.icu.", 14f, GymColors.DIM)
        /** How long the day is without and with [p], on top of what you picked for it already; true when that is over your limit. */
        fun dayLine(p: BuildKit.Pick): Pair<String, Boolean> {
            val now = BuildDay.minutes(items, p.date) + chosen(without = p).filter { it.date == p.date && it.key != p.key }.sumOf { BuildDay.adds(it) }; val then = now + BuildDay.adds(p); val over = limit > 0 && then > limit
            return (if (p.act == BuildKit.Act.BIKE) "${p.note} · ${Fmt.dur(now)} → ${Fmt.dur(then)}" else "${Fmt.dur(now)} that day already, ${Fmt.dur(then)} with this") + (if (over) ": over ${Fmt.dur(limit)}" else "") to over
        }
        fun row(c: LinearLayout, p: BuildKit.Pick, day: Pair<String, Boolean>?) = pickRow(c, p, selected.contains(p.key), line(proj(listOf(p))), p.load > 0 && over(chosen(extra = p)), guard, day) { on ->
            if (on) selected.add(p.key) else selected.remove(p.key)
            render()
        }
        if (extra != null) {
            val days = generateSequence(maxOf(pc.from, today.plusDays(1))) { it.plusDays(1) }.takeWhile { !it.isAfter(pc.to) }.map { it to BuildDay.parts(items, it) }.toList()
            if (days.isNotEmpty()) { val c = ui.card(col); ui.label(c, "Already on your calendar", "Planned time each day in intervals.icu. Dashed line = the most you want in a day. Walks are outlined because they don't count towards it.")
                val v = BuildDaysView(this, days, limit); ui.addView(c, v, top = 6)
                Scrubber.attach(v) { x, _ -> val i = v.indexAt(x); val (d, m) = days[i]; Scrubber.Info(v.xAt(i), emptyList(), listOf(Scrubber.Line("${dayLabel(d)} · ${Fmt.dur(BuildDay.minutes(items, d))}")) + BuildDay.Part.entries.mapNotNull { k -> m[k]?.takeIf { it > 0 }?.let { Scrubber.Line("${k.label.substringBefore(" (")} ${Fmt.dur(it)}", k.color) } }) }
                ui.text(c, android.text.SpannableStringBuilder().apply { for (k in BuildDay.Part.entries) { if (isNotEmpty()) append("   "); val a = length; append("● "); setSpan(android.text.style.ForegroundColorSpan(k.color), a, length, 0); append(k.label.replace(' ', '\u00A0')) } }, 12.5f, GymColors.DIM, top = 6) }
            fun full(c: LinearLayout, t: String, sub: String, right: String) { val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(8), 0, ui.dp(6)) }; val l = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }; ui.text(l, t, 14f); ui.text(l, sub, 12f, GymColors.FAINT); r.addView(l, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)); ui.text(r, right, 13.5f, GymColors.GOOD); c.addView(r) }
            if (extra.days > 0) { val c = ui.card(col); ui.label(c, "Bike · ${BuildDay.WEEKDAY_RIDES} × ${BuildDay.RIDE}m weekdays, ${BuildDay.WEEKEND_RIDES} × ${BuildDay.RIDE}m weekends")
                for (p in extra.rides) row(c, p, dayLine(p))
                if (extra.full > 0) full(c, if (extra.rides.isEmpty()) (if (extra.days == 1) "1 day" else "All ${extra.days} days") else "${extra.full} other day${if (extra.full == 1) "" else "s"}", "every ride is on your calendar", "✓ Full") }
            if (extra.weeks.isNotEmpty()) { val c = ui.card(col); ui.label(c, "Walks · ${BuildDay.WALKS} a week")
                for ((m, on) in extra.weeks) { val ps = extra.walks.filter { BuildDay.monday(it.date) == m }; for (p in ps) row(c, p, "${p.note} · not counted in your day" to false)
                    if (ps.isEmpty()) full(c, "${BuildKit.dayLabel(m)} – ${BuildKit.dayLabel(m.plusDays(6))}", on.joinToString { it.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH) }.ifEmpty { "no day left to add one" }, if (on.size >= BuildDay.WALKS) "✓ ${on.size} of ${BuildDay.WALKS}" else "${on.size} of ${BuildDay.WALKS}") } }
        }
        for ((act, label) in groups) {
            val ps = plan.picks.filter { it.act == act }
            if (ps.isEmpty()) continue
            val c = ui.card(col)
            ui.label(c, label)
            for (p in ps) row(c, p, if (taper) null else dayLine(p))
        }
        if (plan.skips.isNotEmpty()) {
            val k = ui.card(col)
            ui.label(k, "Left alone")
            for (sk in plan.skips) ui.text(k, sk.text, 13f, GymColors.FAINT, top = 3)
        }

        // selected: the combined impact and Apply
        val sel = chosen()
        val total = sel.sumOf { it.load }
        val sc = ui.card(col)
        ui.label(sc, "Selected")
        ui.text(sc, if (sel.isEmpty()) "Nothing selected" else "${sel.size} change${if (sel.size == 1) "" else "s"} · load ${WhatIf.signedInt(total)}", 15f, GymColors.TEXT, bold = true, top = 2)
        val combined = if (sel.isEmpty()) null else proj(sel)
        line(combined)?.let { ui.text(sc, it, 13f, GymColors.DIM, top = 2) }
        val overAll = sel.isNotEmpty() && over(sel)
        if (!taper) ui.text(sc, if (guard == 0) "Form guard off" else "Guard: stop at Form ${FormCalc.fmt(guard.toDouble())} · " + if (overAll) "over the guard" else "OK",
            12.5f, if (overAll) GymColors.BAD else GymColors.GOOD, top = 2)
        if (PreviewStore.active(this)) ui.text(col, PreviewStore.ASKS_FIRST, 12.5f, GymColors.WARN, top = 4)
        ui.button(col, if (applying) "Applying…" else if (sel.isEmpty()) "Apply" else "Apply ${sel.size} change${if (sel.size == 1) "" else "s"}", primary = true,
            enabled = sel.isNotEmpty() && !applying) {
            if (applying) return@button
            val msg = "Writes ${sel.size} change${if (sel.size == 1) "" else "s"} to intervals.icu, each logged with Undo (Changes page):\n\n" +
                sel.joinToString("\n") { "• ${it.title} (load ${WhatIf.signedInt(it.load)})" } +
                (if (overAll) "\n\nThis takes Form below your ${FormCalc.fmt(guard.toDouble())} guard." else "")
            AlertDialog.Builder(this).setTitle(if (overAll) "Over the guard · apply anyway?" else "Apply?")
                .setMessage(LoadImpactUi.message(msg, line(combined)))
                .setPositiveButton(if (overAll) "Apply anyway" else "Apply") { _, _ ->
                    if (applying) return@setPositiveButton
                    applying = true
                    val toApply = sel
                    selected.clear()
                    render()
                    bg({
                        PreviewAsk.check(this)
                        val r = PhaseWrites.apply(this, toApply, pc.tag)
                        if (r.failed.isEmpty()) "Applied: ${r.recs.size} change${if (r.recs.size == 1) "" else "s"} (Undo on the Changes page)"
                        else "Applied ${r.recs.size}; not applied: ${r.failed.joinToString("; ").take(300)}"
                    }) { applying = false; pickItems = null; loadPicks() }
                }.setNegativeButton("Cancel", null).show()
        }
        ui.button(col, "Changes (Undo) ›") { startActivity(intent(this, MODE_CHANGES)) }
    }

    /** One pick: title, its impact line (red and asking first when it crosses the guard), and an on / off switch. */
    private fun pickRow(parent: LinearLayout, p: BuildKit.Pick, on: Boolean, impact: String?, overGuard: Boolean, guard: Int, day: Pair<String, Boolean>? = null, toggle: (Boolean) -> Unit) {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(8), 0, ui.dp(6)) }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        left.addView(TextView(this).apply { text = p.title; textSize = 14f; setTextColor(if (p.applicable) GymColors.TEXT else GymColors.DIM) })
        if (day != null) left.addView(TextView(this).apply { text = day.first; textSize = 12f; setTextColor(if (day.second) GymColors.WARN else GymColors.FAINT) })
        val sub = listOfNotNull(impact, p.note.takeIf { day == null }, if (overGuard) "over the ${FormCalc.fmt(guard.toDouble())} guard · Apply anyway?" else null).joinToString("\n")
        if (sub.isNotEmpty()) left.addView(TextView(this).apply { text = sub; textSize = 12f; setTextColor(if (overGuard) GymColors.BAD else GymColors.FAINT) })
        r.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(this).apply { text = WhatIf.signedInt(p.load); textSize = 13f; setTextColor(if (p.load >= 0) GymColors.DIM else GymColors.GOOD); setPadding(ui.dp(8), 0, ui.dp(8), 0) })
        if (p.applicable) {
            val chip = ui.chip(if (on) "On" else "Off", on) {
                if (!on && overGuard) AlertDialog.Builder(this).setTitle("Over the guard")
                    .setMessage(LoadImpactUi.message("${p.title} takes Form below your ${FormCalc.fmt(guard.toDouble())} guard. Add it anyway?", impact))
                    .setPositiveButton("Yes, add it") { _, _ -> toggle(true) }.setNegativeButton("Cancel", null).show()
                else toggle(!on)
            }
            r.addView(chip)
        } else r.addView(TextView(this).apply { text = "advice"; textSize = 12f; setTextColor(GymColors.FAINT) })
        parent.addView(r)
    }

    // ================================================================ plan ahead

    private var step = 1
    private var range = 0
    private var quick = ""
    private var gymOk = true
    private var days: List<TravelPlan.Day> = emptyList()
    private var planCtx: TravelPlan.Ctx? = null

    private fun planDates(): List<LocalDate> {
        val today = LocalDate.now()
        val trip = TravelStore.trip(this)
        val end = trip?.let { TravelPhases.travelEnd(it, today, TravelStore.homeOn(this)).let { e -> maxOf(e, it.end) } } ?: today.plusDays(2)
        val first = if (trip != null && today.plusDays(1).isBefore(trip.start)) trip.start else today.plusDays(1)
        return when (range) {
            0 -> listOf(first)
            1 -> listOf(first, first.plusDays(1))
            else -> generateSequence(first) { it.plusDays(1) }.takeWhile { !it.isAfter(end) }.take(14).toList().ifEmpty { listOf(first) }
        }
    }

    private fun plan() {
        val s = Prefs.snapshot(this)
        ui.header(col, "Plan ahead", "Step $step of 3 · ${listOf("your days", "the sections", "review and save")[step - 1]}", onBack = { if (step > 1) { step--; render() } else finish() })
        if (s == null) { ui.text(ui.card(col), "Loading your week from intervals.icu… open this again in a moment.", 14f, GymColors.DIM); return }
        when (step) {
            1 -> planStep1(s)
            2 -> planStep2()
            else -> planStep3()
        }
    }

    private fun planStep1(s: Snapshot) {
        val c = ui.card(col)
        ui.label(c, "Which days")
        ui.chipRow(c, listOf("Tomorrow", "Next 2 days", "Rest of trip").mapIndexed { i, l -> ui.chip(l, range == i) { range = i; render() } })
        val dates = planDates()
        ui.text(c, dates.joinToString(" · ") { dayLabel(it) }.take(160), 12.5f, GymColors.FAINT, top = 6)

        val q = ui.card(col)
        ui.label(q, "What's on (optional)", "Type it like you'd say it: \"Sat theme park 9 to 5, lots of walking. Sun beach after lunch, free morning, hotel gym.\" " +
            "Busy times are left alone; walks count as walks; the free parts get suggestions. You can change every section next.")
        val et = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 3; gravity = Gravity.TOP or Gravity.START
            hint = "Sat museum 10 to 4. Sun free morning, dinner 6 to 9"
            setTextColor(GymColors.TEXT); setHintTextColor(GymColors.FAINT); textSize = 14f
            setBackgroundResource(R.drawable.input_bg); setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10))
            setText(quick)
        }
        ui.addView(q, et, top = 6)
        ui.chipRow(q, listOf(ui.chip("Gym nearby", gymOk) { quick = et.text.toString(); gymOk = true; render() }, ui.chip("No gym", !gymOk) { quick = et.text.toString(); gymOk = false; render() }))

        val c0 = TravelWrites.ctx(this, s, LocalDate.now(), gymOk)
        ui.text(col, TravelPlan.whereText(c0), 12.5f, GymColors.DIM).apply { setPadding(ui.dp(4), 0, 0, 0) }
        ui.button(col, "Next ›", primary = true) {
            quick = et.text.toString()
            if (TravelPlan.mentionsGym(quick)) gymOk = true
            val ctx = TravelWrites.ctx(this, s, LocalDate.now(), gymOk, weather = true)
            val parsed = TravelPlan.parseQuick(quick, dates)
            val saved = TravelWrites.savedPlan(this).associateBy { it.date }
            val base = dates.map { d -> parsed[d]?.let { TravelPlan.Day(d, it) } ?: saved[d]?.let { sd -> TravelPlan.Day(d, sd.slots.mapValues { (_, sl) -> sl.copy(pick = null) }) } ?: TravelPlan.Day(d, emptyMap()) }
            planCtx = ctx
            days = TravelPlan.suggest(base, ctx)
            step = 2; render()
        }
    }

    private fun sectionText(sl: TravelPlan.Slot): Pair<String, Int> {
        val pk = sl.pick
        return when {
        pk != null -> (pk.title + (if (pk.kind == TravelPlan.Kind.PLANNED) " · planned" else "")) to when (pk.kind) {
            TravelPlan.Kind.PLANNED -> GymColors.DIM; TravelPlan.Kind.LONG -> GymColors.GOOD; TravelPlan.Kind.SUBT -> GymColors.WARN; TravelPlan.Kind.GYM -> GymColors.ORANGE; else -> GymColors.LINK
        }
        sl.use == TravelPlan.Use.BUSY -> ("busy" + sl.note.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()) to GymColors.FAINT
        sl.use == TravelPlan.Use.WALK -> ("${if (sl.hike) "hike" else "walk"} ${Fmt.dur(sl.walkMin)}" + sl.note.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()) to GymColors.TEXT
        else -> "free" to GymColors.FAINT
        }
    }

    private fun planStep2() {
        val c = planCtx ?: run { step = 1; render(); return }
        ui.text(col, "Tap a section to change it. Suggestions: long run first, then SubT minutes, then any run, then gym.", 12.5f, GymColors.DIM).apply { setPadding(ui.dp(4), 0, 0, ui.dp(8)) }
        for ((i, d) in days.withIndex()) {
            val card = ui.card(col)
            ui.label(card, dayLabel(d.date), right = if (d.addedLoad > 0) "adds load ${d.addedLoad.toInt()}" else null)
            for (sec in TravelPlan.Sec.entries) {
                val sl = d.slot(sec)
                val (t, color) = sectionText(sl)
                val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(8), 0, ui.dp(8)) }
                r.addView(TextView(this).apply { text = "${sec.label} ${sec.range}"; textSize = 13f; setTextColor(GymColors.DIM) }, LinearLayout.LayoutParams(ui.dp(118), ViewGroup.LayoutParams.WRAP_CONTENT))
                r.addView(TextView(this).apply { text = t; textSize = 14f; setTextColor(color) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                r.addView(TextView(this).apply { text = "›"; textSize = 16f; setTextColor(GymColors.FAINT) })
                r.setOnClickListener { editSection(i, sec, c) }
                card.addView(r)
                // where to run it: the top route at that day's stop for the suggested start time
                val pk = sl.pick
                if (pk != null && pk.type.contains("Run", true) && pk.kind != TravelPlan.Kind.GYM) runCatching { RouteUi.planLine(this, d.date, pk.startMin) }.getOrNull()?.let { w ->
                    card.addView(TextView(this).apply { text = w; textSize = 12.5f; setTextColor(GymColors.LINK); setPadding(ui.dp(118), 0, 0, ui.dp(6)); setOnClickListener { RouteUi.open(this@TravelActivity) } })
                }
            }
        }
        runCatching { RouteUi.prefetchStops(this, days.map { it.date }) { if (step == 2) render() } }
        ui.button(col, "Review ›", primary = true) { step = 3; render() }
    }

    private fun editSection(dayIdx: Int, sec: TravelPlan.Sec, c: TravelPlan.Ctx) {
        val d = days[dayIdx]
        val sl = d.slot(sec)
        val current = sl.pick
        if (current != null && current.kind == TravelPlan.Kind.PLANNED) {
            AlertDialog.Builder(this).setTitle(current.title).setMessage("Planned in intervals.icu. The travel plan shows it here and never changes it.").setPositiveButton("OK", null).show()
            return
        }
        val opts = TravelPlan.options(sec, d, days, c)
        val walkMin = (sec.hours * 60 / 2 / 15) * 15
        val labels = ArrayList<CharSequence>()
        val acts = ArrayList<() -> TravelPlan.Slot>()
        if (current != null) {
            labels += "Start time · ${String.format(Locale.US, "%02d:%02d", current.startMin / 60, current.startMin % 60)}…"
            acts += { pickTime(dayIdx, sec, sl, current); sl }
        }
        labels += "Busy"; acts += { TravelPlan.Slot(TravelPlan.Use.BUSY, sl.note) }
        labels += "Free (nothing planned)"; acts += { TravelPlan.Slot(TravelPlan.Use.FREE, sl.note) }
        labels += LoadImpactUi.item(this, "Walk ${Fmt.dur(walkMin)}", LoadImpact.add(d.date, TravelPlan.walkLoad(walkMin), "Walk", approx = true))
        acts += { TravelPlan.Slot(TravelPlan.Use.WALK, sl.note, walkMin = walkMin) }
        for (p in opts) {
            val tag = when (p.kind) { TravelPlan.Kind.SUBT -> " · reminder"; TravelPlan.Kind.GYM -> " · reminder"; else -> "" }
            labels += LoadImpactUi.item(this, "${p.title}$tag", LoadImpact.add(d.date, p.load, p.type, approx = true))
            acts += { TravelPlan.Slot(TravelPlan.Use.FREE, sl.note, pick = p) }
        }
        AlertDialog.Builder(this).setTitle("${dayLabel(d.date)} · ${sec.label} ${sec.range}")
            .setItems(labels.toTypedArray()) { _, which ->
                val ns = acts[which]()
                days = days.mapIndexed { i, x -> if (i == dayIdx) TravelPlan.Day(x.date, LinkedHashMap(x.slots).apply { put(sec, ns) }) else x }
                render()
            }.setNegativeButton("Cancel", null).show()
    }

    /** You set a pick's start time yourself: its reminder may then go out from 05:00 (quiet hours otherwise). */
    private fun pickTime(dayIdx: Int, sec: TravelPlan.Sec, sl: TravelPlan.Slot, p: TravelPlan.Pick) {
        android.app.TimePickerDialog(this, { _, h, m ->
            val np = p.copy(startMin = h * 60 + m, chosen = true)
            days = days.mapIndexed { i, x -> if (i == dayIdx) TravelPlan.Day(x.date, LinkedHashMap(x.slots).apply { put(sec, sl.copy(pick = np)) }) else x }
            render()
        }, p.startMin / 60, p.startMin % 60, true).show()
    }

    private fun fullPlan(): LoadImpact.Plan = LoadImpact.Plan(days.flatMap { d ->
        d.picks.filter { it.kind != TravelPlan.Kind.PLANNED }.map { LoadImpact.Change(d.date, it.load, it.type) } +
            (if (d.walkMin > 0) listOf(LoadImpact.Change(d.date, TravelPlan.walkLoad(d.walkMin), "Walk")) else emptyList())
    }, approx = true)

    private fun planStep3() {
        val c = planCtx ?: run { step = 1; render(); return }
        val rv = ui.card(col)
        ui.label(rv, "Your plan", "Loads are estimates from this week's own load per minute (never overestimated); intervals.icu works out the real ones.")
        var writes = 0; var walks = 0
        for (d in days) {
            ui.text(rv, dayLabel(d.date) + if (d.addedLoad > 0) " · adds load ${d.addedLoad.toInt()}" else "", 14f, GymColors.TEXT, bold = true, top = 8)
            var any = false
            for (sec in TravelPlan.Sec.entries) {
                val sl = d.slot(sec)
                val p = sl.pick
                if (p != null) {
                    any = true
                    val how = when { p.kind == TravelPlan.Kind.PLANNED -> "already planned"; p.write -> "added to intervals.icu"; else -> "reminder only" }
                    if (p.write) writes++
                    ui.text(rv, "${sec.label}: ${p.title} · $how", 13f, GymColors.DIM, top = 2)
                }
                if (sl.use == TravelPlan.Use.WALK && sl.walkMin > 0) {
                    any = true
                    if (sl.walkMin >= 20) walks++
                    ui.text(rv, "${sec.label}: ${if (sl.hike) "Hike" else "Walk"} ${Fmt.dur(sl.walkMin)}" + if (sl.walkMin >= 20) " · added to intervals.icu" else "", 13f, GymColors.DIM, top = 2)
                }
            }
            if (!any) ui.text(rv, "Nothing planned", 13f, GymColors.FAINT, top = 2)
        }
        val wk = ui.card(col)
        val weeks = TravelPlan.landings(c, days)
        ui.label(wk, if (weeks.size > 1) "Where the weeks land" else "Where the week lands",
            "Each Monday–Sunday week on its own: done so far + the rest of the calendar + what the plan adds. Floor: half the week's normal planned load (from before travel changed it).")
        for (w in weeks) {
            val label = if (weeks.size > 1) "Week of ${dayLabel(w.monday)}: " else ""
            ui.text(wk, "$label${w.lands.toInt()} · floor ${w.floor.toInt()} · normal ${w.normal.toInt()}", if (weeks.size > 1) 14f else 16f,
                if (w.lands >= w.floor) GymColors.GOOD else GymColors.WARN, top = 4)
        }
        LoadImpactUi.line(this, fullPlan())?.let { ui.text(wk, it, 12.5f, GymColors.DIM, top = 4) }

        val n = writes + walks
        ui.text(col, if (n > 0) "Save keeps the plan on this phone (reminders at the times) and adds $n session${if (n == 1) "" else "s"} to intervals.icu. Nothing existing is changed. Undo takes them all off."
            else "Save keeps the plan on this phone for reminders. Nothing is written to intervals.icu.", 12.5f, GymColors.DIM).apply { setPadding(ui.dp(4), ui.dp(4), 0, 0) }
        if (PreviewStore.active(this)) ui.text(col, PreviewStore.ASKS_FIRST, 12.5f, GymColors.WARN, top = 4)
        ui.button(col, "Save", primary = true) {
            val toSave = days
            Thread {
                runCatching { PreviewAsk.check(this); TravelWrites.savePlan(this, toSave).also { runCatching { TravelAlarm.arm(this) } } }
                    .onSuccess { recs ->
                        if (recs.isEmpty()) runOnUiThread { ui.toast("Plan saved on this phone"); finish() }
                        else SessionFlow.done(this, "Plan saved: ${recs.size} session${if (recs.size == 1) "" else "s"} added to intervals.icu", {
                            var k = 0
                            for (r in recs) runCatching { FixLog.undo(this, r); k++ }
                            "Undone: $k removed"
                        }) { if (!isFinishing) { step = 1; render() } }
                    }
                    .onFailure { SessionFlow.fail(this, it) }
            }.start()
        }
        ui.button(col, "‹ Back to sections") { step = 2; render() }
    }
}
