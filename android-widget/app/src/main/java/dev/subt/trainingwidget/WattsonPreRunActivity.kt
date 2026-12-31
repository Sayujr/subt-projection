package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlin.math.roundToInt

/**
 * Before the run: today's run and its purpose, recovery (HRV vs normal, sleep, the call), the weather and heat note, a sensor check,
 * the audio choice and ECG for this run, then ▶ Start run or "I'll start on my watch" (the clock starts when running is detected).
 */
class WattsonPreRunActivity : Activity() {
    companion object {
        const val EXTRA_EVENT = "event"
        fun open(ctx: Context, eventId: Long?) = ctx.startActivity(Intent(ctx, WattsonPreRunActivity::class.java).apply {
            if (eventId != null) putExtra(EXTRA_EVENT, eventId)
            if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })

        fun purpose(t: WRunType): String = when (t) {
            WRunType.SUBT -> "Sub-threshold: controlled reps just under threshold. Build into each one, never chase."
            WRunType.EASY -> "Easy aerobic volume: relaxed, conversational."
            WRunType.LONG -> "Long aerobic run: patient and even, fuel every 40 minutes."
            WRunType.RECOVERY -> "Recovery: very easy. Shorter is fine."
            WRunType.RACE -> "Race effort: even and controlled early."
            else -> "Run the plan as written."
        }
    }

    private lateinit var col: LinearLayout
    private lateinit var ui: GymUi
    private var w: Workout? = null
    private var plan: WPlan? = null
    private var loading = true
    private var audio = "book"
    private var ecg = false
    private var strydSeen: Boolean? = null
    private var h10Seen: Boolean? = null
    private var scanning = false
    // race mode: distance (km) and A / B finish times as typed ("19:45")
    private var raceKm: String = ""
    private var targetA: String = ""
    private var targetB: String = ""
    private var raceLoaded = false
    /** You switched race mode on for a run that isn't a race or a test. */
    private var racePicked = false
    // time trial / CP test: the power target, and the "Targets: 19:59, 370 W" line read from the workout notes in intervals.icu
    private var targetW: String = ""
    private var notesState = "idle"   // idle, loading, ok, failed
    private var notesTargets: TtTargets.Targets? = null
    private var editedA = false
    private var editedW = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col)
        setContentView(sv)
        val want = intent?.getLongExtra(EXTRA_EVENT, -1L)?.takeIf { it > 0 }
        val runs = WattsonPlanner.today(Prefs.snapshot(this)).first
        w = runs.firstOrNull { it.eventId == want } ?: runs.firstOrNull()
        audio = CoachPrefs.audio(this)
        w?.let { ecg = CoachPrefs.ecg(this, WattsonPlanner.runType(it)) }
        render()
        loadNotes()
        w?.let { run -> WattsonPlanner.fetchPlan(this, run) { p -> runOnUiThread { plan = p; loading = false; if (!isFinishing) render() } } } ?: run { loading = false }
        checkSensors()
    }

    /** A TT or CP test: reads the Targets line from the workout notes, so the fields are filled in. */
    private fun loadNotes() {
        val run = w ?: return
        val ev = run.eventId ?: return
        if (!TtNotes.isTtOrCpTest(run.name) || notesState == "loading") return
        notesState = "loading"
        val app = applicationContext
        Thread {
            val r = runCatching { TtNotes.fetch(app, ev) }
            runOnUiThread {
                r.onSuccess { d -> notesTargets = TtTargets.parse(d); notesState = "ok"; applyNotes() }
                    .onFailure { notesState = "failed"; DebugLog.error("targets from the notes of event $ev", it) }
                if (!isFinishing) render()
            }
        }.start()
    }

    /** Targets already in the notes fill the fields (unless you have typed in them). */
    private fun applyNotes() {
        val t = notesTargets ?: return
        if (!editedA) t.timeSec?.let { targetA = TtTargets.clock(it) }
        if (!editedW) t.powerW?.let { targetW = it.toString() }
    }

    /** The targets typed here differ from the notes (and the notes could be read). */
    private fun targetsChanged(): Boolean = notesState == "ok" && w?.eventId != null &&
        TtTargets.fromFields(targetA, targetW) != (notesTargets ?: TtTargets.Targets(null, null))

    /** Writes the typed targets into the workout notes in the background (Undo in the change log). */
    private fun saveNotes(then: ((TtNotes.Saved) -> Unit)? = null) {
        val ev = w?.eventId ?: return
        val t = TtTargets.fromFields(targetA, targetW)
        val app = applicationContext
        Thread {
            val r = runCatching { TtNotes.save(app, ev, t) }.getOrElse { TtNotes.Saved("Couldn't save to the workout notes: ${ErrText.shown("WattsonPreRunActivity", it)}", null, null) }
            runOnUiThread {
                if (r.recId != null) notesTargets = TtTargets.parse(r.notes)
                if (then != null) then(r) else android.widget.Toast.makeText(app, r.message + if (r.recId != null) " · Undo in the change log" else "", android.widget.Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private fun checkSensors() {
        if (scanning || !CoachUi.hasBle(this)) return
        val stryd = CoachPrefs.stryd(this)?.first; val h10 = CoachPrefs.h10(this)?.first
        if (stryd == null && h10 == null) return
        scanning = true
        CoachUi.scan(this, 6, { true }) { list ->
            scanning = false
            val seen = list.map { it.first }.toSet()
            strydSeen = stryd?.let { it in seen }; h10Seen = h10?.let { it in seen }
            if (!isFinishing) render()
        }
    }

    private fun render() {
        col.removeAllViews()
        val run = w
        ui.header(col, run?.name ?: "No run today", run?.let { WattsonPlanner.runType(it).label + " · " + Fmt.durSec(it.plannedSeconds.takeIf { s -> s > 0 } ?: it.seconds) } ?: "")
        if (run == null) {
            val c = ui.card(col)
            ui.text(c, "Only runs in today's intervals.icu calendar can be started.", 14f, GymColors.DIM)
            return
        }
        val type = WattsonPlanner.runType(run)

        // the run
        val c = ui.card(col)
        ui.label(c, "Today's run")
        ui.text(c, purpose(type), 14f, top = 4)
        val p = plan
        when {
            loading -> ui.text(c, "Loading steps from intervals.icu…", 13f, GymColors.DIM, top = 6)
            p != null -> {
                val work = p.steps.filter { it.kind.isWork }
                val band = work.firstOrNull { it.loW != null }?.let { "${it.loW!!.roundToInt()}–${it.hiW?.roundToInt()} W" }
                ui.text(c, listOfNotNull("${p.steps.size} steps", if (work.size > 1) "${work.size} reps" else null, band).joinToString(" · "), 13f, GymColors.DIM, top = 6)
                if (p.steps.none { it.loW != null }) ui.text(c, "No power targets in this plan: Wattson only times the steps.", 12.5f, GymColors.WARN, top = 4)
            }
        }

        // recovery
        Prefs.snapshot(this)?.let { s -> CoachUi.recovery(this, s) }?.let { r ->
            val rc = ui.card(col)
            ui.label(rc, "Recovery")
            ui.text(rc, r.verdict, 14f, r.call?.color ?: GymColors.TEXT, bold = true, top = 4)
            listOfNotNull(r.hrvLine, r.sleepLine).takeIf { it.isNotEmpty() }?.let { ui.text(rc, it.joinToString(" · "), 13f, GymColors.DIM, top = 2) }
        }

        // weather
        val wx = WattsonPlanner.weather(this)
        if (wx != null) {
            val wc = ui.card(col)
            ui.label(wc, "Weather")
            ui.text(wc, WattsonPlanner.wxLine(wx).ifEmpty { "No reading" }, 14f, top = 4)
            WattsonPlanner.heatNote(wx)?.let { ui.text(wc, it, 13f, GymColors.WARN, top = 2) }
        }

        // sensors
        val sc = ui.card(col)
        ui.label(sc, "Sensors", "Wattson connects to these when the run starts. The check only looks for them nearby.")
        fun status(saved: Pair<String, String>?, seen: Boolean?): Pair<String, Int> = when {
            saved == null -> "Not set up" to GymColors.DIM
            scanning -> "${saved.second} · checking…" to GymColors.DIM
            seen == true -> "${saved.second} · nearby ✓" to GymColors.GOOD
            seen == false -> "${saved.second} · not seen (wake it)" to GymColors.WARN
            else -> saved.second to GymColors.TEXT
        }
        status(CoachPrefs.stryd(this), strydSeen).let { (t, col0) -> ui.row(sc, "Stryd", t, col0) }
        status(CoachPrefs.h10(this), h10Seen).let { (t, col0) -> ui.row(sc, "Polar H10", t, col0) }
        ui.smallButtons(sc, listOf(
            Triple("Check again", false) { if (!CoachUi.hasBle(this)) requestPermissions(CoachUi.blePerms(), CoachUi.REQ_BLE) else { checkSensors(); render() } },
            Triple("Set up", false) { WattsonSettingsActivity.open(this) },
        ))

        // race or time trial: distance and A / B targets, for race mode (pace and time goals). Any other run is a normal run until you switch it on
        val p0 = plan
        val distStep = p0?.steps?.filter { it.kind.isWork && (it.distanceM ?: 0.0) >= 800 }?.maxByOrNull { it.distanceM ?: 0.0 }
        val ttOrCp = TtNotes.isTtOrCpTest(run.name)
        val raceDay = type == WRunType.RACE || ttOrCp
        if (!raceDay && !racePicked) {
            if (distStep != null) ui.text(col, "Practice race? Switch on race mode ›", 13.5f, GymColors.LINK, top = 2).apply { setPadding(ui.dp(4), ui.dp(6), 0, ui.dp(12)) }.setOnClickListener { racePicked = true; render() }
        } else {
            if (!raceLoaded) {
                raceLoaded = true
                val sp = getSharedPreferences("wattson_coach", MODE_PRIVATE)
                val key = run.eventId?.toString() ?: run.date
                raceKm = sp.getString("race_km_$key", null) ?: (distStep?.distanceM ?: run.plannedDistanceM?.takeIf { it > 0 })?.let { fmtKm(it / 1000) } ?: kmFromName(run.name) ?: ""
                targetA = sp.getString("race_a_$key", null) ?: ""
                targetB = sp.getString("race_b_$key", null) ?: ""
                targetW = sp.getString("race_w_$key", null) ?: ""
                applyNotes()
            }
            val rc = ui.card(col)
            ui.label(rc, "Race mode", "For races and time trials: Wattson tells you every km split and where it puts you against A and B. With 600, 400, 200 and 100 m to go it pushes only if a target is within reach (A within 10 s, else B within 15 s); otherwise it stays quiet. Distance comes from Stryd. Pace is only used in race mode.")
            fun field(label: String, value: String, hint: String, set: (String) -> Unit) {
                val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(6), 0, 0) }
                r.addView(android.widget.TextView(this).apply { text = label; textSize = 15f; setTextColor(GymColors.TEXT) }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                r.addView(EditText(this).apply {
                    setText(value); this.hint = hint; textSize = 18f; setTextColor(GymColors.TEXT); setHintTextColor(GymColors.FAINT)
                    inputType = android.text.InputType.TYPE_CLASS_TEXT; setSingleLine()
                    addTextChangedListener(object : android.text.TextWatcher {
                        override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                        override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                        override fun afterTextChanged(e: android.text.Editable?) { set(e?.toString().orEmpty()) }
                    })
                }, LinearLayout.LayoutParams(ui.dp(130), LinearLayout.LayoutParams.WRAP_CONTENT))
                rc.addView(r)
            }
            if (ttOrCp) ui.text(rc, when (notesState) {
                "loading" -> "Reading targets from the workout notes…"
                "failed" -> "Couldn't read the workout notes; type the targets here."
                else -> "Targets from the workout notes:"
            }, 13f, GymColors.DIM, top = 4)
            field("Distance (km)", raceKm, "5") { raceKm = it }
            field("A target", targetA, "19:45") { targetA = it; editedA = true }
            if (ttOrCp) field("Power target (W)", targetW, "370") { targetW = it; editedW = true }
            field("B target", targetB, "20:00") { targetB = it }
            val d = raceKm.replace(",", ".").toDoubleOrNull()
            fun paceOf(t: String): String? = secs(t)?.let { sec -> d?.takeIf { it > 0 }?.let { km -> val p = (sec / km).roundToInt(); "${WattsonRace.clock((p * 1.609344).roundToInt())} /mi (${WattsonRace.clock(p)} /km)" } }
            listOfNotNull(paceOf(targetA)?.let { "A: $it" }, paceOf(targetB)?.let { "B: $it" }).takeIf { it.isNotEmpty() }?.let { ui.text(rc, it.joinToString("\n"), 12.5f, GymColors.DIM, top = 4) }
            if (ttOrCp) ttCards(rc, p0)
            if (!raceDay) ui.smallButtons(rc, listOf(Triple("Switch race mode off", false) { racePicked = false; render() }))
        }

        // audio and ECG for this run
        val ac = ui.card(col)
        ui.label(ac, "This run")
        ui.text(ac, "Between reps", 12.5f, GymColors.DIM, top = 4)
        ui.chipRow(ac, listOf("book" to "Book", "fun" to "Fun", "silence" to "Silence").map { (k, l) -> ui.chip(l, audio == k) { audio = k; render() } })
        ui.chipRow(ac, listOf(ui.chip(if (ecg) "ECG: on" else "ECG: off", ecg) { ecg = !ecg; render() }))

        ui.button(col, if (loading) "Loading…" else "▶ Start run", primary = true, enabled = !loading) { start("run") }
        ui.button(col, "I'll start on my watch", enabled = !loading) { start("watch") }
        ui.text(col, "On your watch: Wattson waits and starts its clock when it sees you running.", 12f, GymColors.FAINT, top = 6)
    }

    /** Time trial / CP test: the band note, what Wattson says about the power target, and the Targets line in the workout notes. */
    private fun ttCards(rc: LinearLayout, p: WPlan?) {
        val band = p?.steps?.filter { it.kind.isWork && it.loW != null }?.maxByOrNull { it.distanceM ?: it.seconds.toDouble() }
            ?.let { "${it.loW!!.roundToInt()}–${it.hiW?.roundToInt()} W" }
        if (band != null) ui.text(rc, "Band still judged as in the workout: $band", 12f, GymColors.FAINT, top = 6)
        val t = TtTargets.fromFields(targetA, targetW)
        t.powerW?.let { pw ->
            val wc = ui.card(col)
            ui.label(wc, "What Wattson says", "The power target is only spoken. The workout's own band still decides in band or out of band. Nothing negative, ever (the race rule).")
            val lines = listOfNotNull(
                "“1 km ${t.timeSec?.let { s -> raceKm.replace(",", ".").toDoubleOrNull()?.takeIf { it > 0 }?.let { km -> WattsonRace.clock((s / km).roundToInt()) } } ?: "3:59"}. $pw watts, right on it.”",
                t.timeSec?.let { s -> "“Halfway ${WattsonRace.clock(s / 2)}, on ${TtTargets.clock(s)} pace.”" },
                "“Settle into $pw.”  (only if under)",
            )
            ui.text(wc, lines.joinToString("\n"), 13f, top = 4)
            ui.text(wc, "Nothing negative, ever (race rule).", 12f, GymColors.FAINT, top = 4)
        }
        if (w?.eventId == null) return
        val nc = ui.card(col)
        ui.label(nc, "In intervals.icu (workout notes)")
        val line = TtTargets.line(t)
        ui.text(nc, line ?: "No targets yet", 15f, if (line != null) GymColors.GOOD else GymColors.DIM, bold = line != null, top = 4)
        ui.text(nc, "Entered here → written into the workout notes; already in the notes → filled in here.", 12f, GymColors.DIM, top = 4)
        if (targetsChanged()) ui.smallButtons(nc, listOf(Triple("Save to workout notes", false) { saveNotes { r ->
            if (isFinishing) return@saveNotes
            render()
            val b = android.app.AlertDialog.Builder(this).setMessage(r.message).setPositiveButton("OK", null)
            val id = r.recId
            if (id != null) b.setNegativeButton("Undo") { _, _ ->
                val app = applicationContext
                Thread {
                    val msg = runCatching { IcuUndo.run(app, IcuUndo.fix(listOf(id))) }.getOrElse { "Couldn't undo: ${ErrText.shown("WattsonPreRunActivity", it)}" }
                    runOnUiThread { android.widget.Toast.makeText(app, msg, android.widget.Toast.LENGTH_LONG).show(); notesState = "idle"; loadNotes() }
                }.start()
            }
            b.show()
        } }))
    }

    private fun start(mode: String) {
        val run = w ?: return
        val p = plan ?: WattsonPlanner.planFrom(null, run, WattsonPlanner.cp(this))
        var st = WattsonPlanner.buildStart(this, p, mode, ecg, audio, WattsonPlanner.weather(this))
        val km = raceKm.replace(",", ".").toDoubleOrNull()?.takeIf { it > 0 }
        val racing = raceLoaded && (racePicked || WattsonPlanner.runType(run) == WRunType.RACE || TtNotes.isTtOrCpTest(run.name))
        if (racing && km != null) {
            st = st.copy(raceDistM = km * 1000, targetASec = secs(targetA), targetBSec = secs(targetB), powerTargetW = TtTargets.parsePower(targetW))
            // the race step (its distance is the race distance) is a work step that ends at the distance, whatever intervals.icu flags it as
            st.plan?.let { pl ->
                val idx = pl.steps.indexOfFirst { it.distanceM?.let { m -> kotlin.math.abs(m - km * 1000) < km * 100 } == true }
                if (idx >= 0) st = st.copy(plan = pl.copy(steps = pl.steps.mapIndexed { i, x -> if (i == idx) x.copy(kind = WStepKind.WORK, seconds = 0) else x }))
            }
            val key = run.eventId?.toString() ?: run.date
            getSharedPreferences("wattson_coach", MODE_PRIVATE).edit().putString("race_km_$key", raceKm).putString("race_a_$key", targetA).putString("race_b_$key", targetB)
                .putString("race_w_$key", targetW).apply()
        }
        // typed targets that differ from the notes go into the workout notes (Undo in the change log)
        if (racing && targetsChanged()) saveNotes()
        runCatching { WattsonLink.send(this, WattsonLink.ACTION_START, st.toBundle()) }
            .onFailure { ui.toast("Couldn't start Wattson: ${ErrText.shown("WattsonPreRunActivity", it)}"); return }
        WattsonLiveActivity.open(this)
        finish()
    }

    /** "19:45" or "1:28:30" to seconds; null if not a time. */
    private fun secs(t: String): Int? {
        val parts = t.trim().split(":").map { it.trim().toIntOrNull() ?: return null }
        return when (parts.size) { 2 -> parts[0] * 60 + parts[1]; 3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]; else -> null }?.takeIf { it > 0 }
    }
    private fun fmtKm(km: Double): String = if (kotlin.math.abs(km - km.roundToInt()) < 0.01) km.roundToInt().toString() else String.format(java.util.Locale.US, "%.2f", km)
    /** "TT 5K", "10k race", "Half marathon" to km. */
    private fun kmFromName(n: String): String? {
        val l = n.lowercase()
        Regex("""(\d+(?:\.\d+)?)\s*k(?:m)?\b""").find(l)?.let { return it.groupValues[1] }
        return when { "half" in l -> "21.0975"; "marathon" in l -> "42.195"; "mile" in l -> "1.609"; else -> null }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        checkSensors(); render()
    }

    override fun onResume() { super.onResume(); if (::col.isInitialized && !loading) render() }
}
