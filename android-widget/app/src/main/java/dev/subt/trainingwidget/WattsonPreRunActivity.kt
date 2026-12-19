package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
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
        w?.let { run -> WattsonPlanner.fetchPlan(this, run) { p -> runOnUiThread { plan = p; loading = false; if (!isFinishing) render() } } } ?: run { loading = false }
        checkSensors()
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
                if (p.steps.none { it.loW != null }) ui.text(c, "No power targets in this plan: the coach only times the steps.", 12.5f, GymColors.WARN, top = 4)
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

    private fun start(mode: String) {
        val run = w ?: return
        val p = plan ?: WattsonPlanner.planFrom(null, run, WattsonPlanner.cp(this))
        val st = WattsonPlanner.buildStart(this, p, mode, ecg, audio, WattsonPlanner.weather(this))
        runCatching { WattsonLink.send(this, WattsonLink.ACTION_START, st.toBundle()) }
            .onFailure { ui.toast("Couldn't start the coach: ${it.message ?: it.javaClass.simpleName}"); return }
        WattsonLiveActivity.open(this)
        finish()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        checkSensors(); render()
    }

    override fun onResume() { super.onResume(); if (::col.isInitialized && !loading) render() }
}
