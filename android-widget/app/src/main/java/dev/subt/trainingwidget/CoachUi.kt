package dev.subt.trainingwidget

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The Coach tab: today's startable workouts (intervals.icu calendar only: main run first, then gym), the morning briefing with Listen,
 * "Not feeling it", and the way into Coach settings. Also the optional thin run strip for Today ([todayStrip]).
 */
object CoachUi {
    const val REQ_MIC = 7401
    const val REQ_BLE = 7402
    const val REQ_FOLDER = 7403

    fun render(a: Activity, col: LinearLayout, onChange: () -> Unit) {
        val ui = GymUi(a)
        val s = Prefs.snapshot(a)
        val (runs, gym) = WattsonPlanner.today(s)

        WattsonLive.current()?.takeIf { it.running }?.let { live ->
            val c = ui.card(col)
            ui.label(c, "Run in progress", right = "● live", rightColor = GymColors.GOOD)
            ui.text(c, live.plan?.name ?: "Run", 16f, bold = true, top = 4)
            ui.button(c, "Open live screen", primary = true) { WattsonLiveActivity.open(a) }
        }

        // ---- today's workouts
        val c = ui.card(col)
        ui.label(c, "Today", "Only workouts in today's intervals.icu calendar can be started. The main run comes first, then gym.")
        if (runs.isEmpty() && gym.isEmpty()) ui.text(c, if (s == null) "Loading…" else "Nothing left to start today.", 14f, GymColors.DIM, top = 6)
        for (w in runs) {
            val type = WattsonPlanner.runType(w)
            ui.text(c, w.name, 16f, bold = true, top = 8)
            val sub = listOfNotNull(type.label, Fmt.durSec(w.plannedSeconds.takeIf { it > 0 } ?: w.seconds).takeIf { w.seconds > 0 || w.plannedSeconds > 0 },
                WattsonPlanner.startTime(w)?.let { WattsonPlanner.shortLabel(w).substringAfterLast(" · ") }, w.steps?.take(70))
            ui.text(c, sub.joinToString(" · "), 12.5f, GymColors.DIM)
            ui.smallButtons(c, listOf(
                Triple("▶ Start run", true) { WattsonPreRunActivity.open(a, w.eventId) },
                Triple("Not feeling it", false) { notFeelingIt(a, w, onChange) },
            ))
        }
        for (w in gym) {
            ui.text(c, w.name, 16f, bold = true, top = 10)
            ui.text(c, listOfNotNull("Gym", Fmt.durSec(w.seconds).takeIf { w.seconds > 0 }).joinToString(" · "), 12.5f, GymColors.DIM)
            ui.smallButtons(c, listOf(Triple("Start gym", true) { startGym(a, w) }))
        }

        // ---- morning briefing
        val b = ui.card(col)
        val lines = briefing(a, s)
        ui.label(b, "Morning briefing", "Put together from what the app already has: today's plan, recovery (HRV, sleep, Form), the week so far and the weather. Rules only; nothing is generated.")
        lines.forEach { ui.text(b, "• $it", 14f, top = 4) }
        ui.smallButtons(b, listOf(
            Triple("▶ Listen", true) { CoachTts.say(a, lines.joinToString(". ") { it.replace("·", ",") }) },
            Triple("■ Stop", false) { CoachTts.stop() },
        ))

        // ---- settings
        val st = ui.card(col)
        ui.label(st, "Coach")
        val talkLine = CoachPrefs.TYPES.joinToString(" · ") { "${it.label} ${CoachPrefs.talk(a, it).label.lowercase()}" }
        ui.text(st, talkLine, 12.5f, GymColors.DIM, top = 4)
        ui.text(st, listOfNotNull(CoachPrefs.stryd(a)?.second ?: "No Stryd", CoachPrefs.h10(a)?.second ?: "No H10",
            "between reps: ${CoachPrefs.audio(a)}").joinToString(" · "), 12.5f, GymColors.DIM)
        ui.button(st, "Coach settings") { WattsonSettingsActivity.open(a) }
    }

    private fun startGym(a: Activity, w: Workout) {
        val routineId = runCatching {
            val b = GymPlan.build(a)
            b.session(LocalDate.now())?.let { GymStore.routineIds(a)[GymPlan.routineTitle(a, it)] }
        }.getOrNull()
        // today's planned gym event picks the routine; the app's own routine is only a hint (same as the Today gym card)
        GymLogActivity.open(a, null, w.eventId, fromRun = false, hint = routineId)
    }

    // ======================================================================== briefing

    /** Rule-based lines from the snapshot, recovery call, week and weather. */
    fun briefing(ctx: Context, s: Snapshot?): List<String> {
        if (s == null) return listOf("No data yet. Pull to refresh on Today.")
        val out = ArrayList<String>()
        val (runs, gym) = WattsonPlanner.today(s)
        val main = runs.firstOrNull()
        out += when {
            main != null -> "Today: ${main.name}" + (WattsonPlanner.startTime(main)?.let { " at " + WattsonPlanner.shortLabel(main).substringAfterLast(" · ") } ?: "") +
                (if (gym.isNotEmpty()) ", then gym" else "")
            gym.isNotEmpty() -> "Today: gym, no run"
            else -> "Rest day"
        }
        recovery(ctx, s)?.let { r ->
            out += r.verdict
            listOfNotNull(r.hrvLine, r.sleepLine).takeIf { it.isNotEmpty() }?.let { out += it.joinToString(" · ") }
        }
        // the week so far
        val done = s.week.filter { it.status == WorkoutStatus.DONE }.sumOf { it.load }
        val left = s.week.filter { it.status == WorkoutStatus.PLANNED && it.date > s.today }
        val leftRuns = left.count { WattsonPlanner.isRun(it) }
        out += "Week: load $done done" + (if (leftRuns > 0) ", $leftRuns more run${if (leftRuns == 1) "" else "s"} after today" else "")
        WattsonPlanner.weather(ctx)?.let { x ->
            val line = WattsonPlanner.wxLine(x)
            if (line.isNotEmpty()) out += "Weather now: $line"
            WattsonPlanner.heatNote(x)?.let { out += it }
        }
        runCatching { RunWindows.todayLine(ctx)?.lines()?.firstOrNull() }.getOrNull()?.let { out += it }
        return out
    }

    data class Recovery(val verdict: String, val hrvLine: String?, val sleepLine: String?, val hrvLow: Boolean, val sleepShort: Boolean, val call: Verdict.Call?)

    fun recovery(ctx: Context, s: Snapshot): Recovery? {
        if (s.days.isEmpty()) return null
        val hrvToday = Prefs.hrvOverride(ctx)
        val r = Verdict.compute(s, Prefs.rhrOverride(ctx), hrvToday, Prefs.lt1(ctx))
        val d = Verdict.callDay(s, Prefs.rhrOverride(ctx), hrvToday)
        val base = s.days.mapNotNull { it.hrv }.dropLast(1).takeLast(42)
        var hrvLow = false
        val hrvLine = d.hrv?.let { h ->
            if (base.size >= 10) {
                val m = base.average(); val sd = sqrt(base.sumOf { (it - m) * (it - m) } / maxOf(1, base.size - 1))
                hrvLow = h < m - sd
                "HRV ${h.roundToInt()} vs ${m.roundToInt()} normal" + if (hrvLow) " (low)" else ""
            } else "HRV ${h.roundToInt()}"
        }
        val sl = d.sleepSecs?.div(3600)?.takeIf { it <= 14 }
        val sleepLine = sl?.let { "sleep ${String.format(Locale.US, "%.1f", it)} h" }
        return Recovery(r?.let { "${it.call.label}: ${it.headline}" } ?: "No recovery call yet", hrvLine, sleepLine, hrvLow, sl != null && sl < 6, r?.call)
    }

    // ======================================================================== not feeling it

    /** Asks why, reads recovery, and suggests. Any change goes through the app's existing paths (remove with undo, move, fit elsewhere). */
    fun notFeelingIt(a: Activity, w: Workout, onChange: () -> Unit) {
        val reasons = arrayOf("Tired", "Sore", "Busy", "Just not feeling it")
        AlertDialog.Builder(a).setTitle("What's up?").setItems(reasons) { _, i -> suggest(a, w, reasons[i], onChange) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun suggest(a: Activity, w: Workout, why: String, onChange: () -> Unit) {
        val s = Prefs.snapshot(a)
        val r = s?.let { recovery(a, it) }
        val quality = WattsonPlanner.runType(w).let { it == WRunType.SUBT || it == WRunType.RACE }
        val form = s?.let { Verdict.basis(it)?.form }
        val deepFatigue = form != null && FormZone.of(form) == FormZone.HIGH_RISK
        val facts = listOfNotNull(r?.hrvLine, r?.sleepLine, form?.let { "Form ${FormCalc.fmt(it)}" }).joinToString(" · ")
        val bodySaysRest = (r?.hrvLow == true) || (r?.sleepShort == true) || deepFatigue || r?.call == Verdict.Call.BACK_OFF
        class Opt(val label: String, val run: () -> Unit)
        val skip = Opt("Skip today") { DayRemove.ask(a, w, onChange) }
        val move = Opt("Move it") { MoveDay.open(a, w, onChange) }
        val fit = Opt("Fit it elsewhere") { SwapActivity.open(a, LocalDate.now(), w.eventId, Swaps.Trigger.MANUAL, why) }
        val ten = Opt("Just do ten minutes") { WattsonPreRunActivity.open(a, w.eventId) }
        val (msg, opts) = when {
            why == "Busy" -> "Short on time. Ten minutes easy still counts, or move the session to another day." to listOf(ten, move, fit)
            bodySaysRest && (why == "Tired" || why == "Sore") ->
                "Your numbers agree: rest is the better call today. A short easy run (20–30 min, easy band) is the other option. Change it in intervals.icu if you go that way." to listOf(skip, fit, ten)
            why == "Sore" -> (if (quality) "Sore legs and a quality session: fit the session elsewhere and run short and easy today." else "Keep it short and easy today, and stop if the soreness gets worse.") to
                (if (quality) listOf(fit, ten, skip) else listOf(ten, move, skip))
            why == "Tired" -> "Recovery looks OK. Start with ten minutes easy; if you still feel flat, stop there and call it a day." to listOf(ten, move, skip)
            else -> "Your recovery numbers look fine. Just do ten minutes: most days the feeling goes once you're moving. If not, stop and move it." to listOf(ten, move, skip)
        }
        AlertDialog.Builder(a).setTitle(why)
            .setMessage(msg + if (facts.isNotEmpty()) "\n\n$facts" else "")
            .setPositiveButton(opts[0].label) { _, _ -> opts[0].run() }
            .setNeutralButton(opts[1].label) { _, _ -> opts[1].run() }
            .setNegativeButton(opts[2].label) { _, _ -> opts[2].run() }
            .show()
    }

    // ======================================================================== the Today strip

    /** The optional thin "Run in 25 min · 4×8 SubT · Start ▶" strip: only with the setting on and a run planned within 2 h. */
    fun todayStrip(a: Activity, col: LinearLayout) {
        if (!CoachPrefs.showStrip(a)) return
        val ui = GymUi(a)
        val live = WattsonLive.current()?.takeIf { it.running }
        val text: String
        val onTap: () -> Unit
        if (live != null) {
            text = WattsonWidget.liveLine(live) + " · Open ▶"
            onTap = { WattsonLiveActivity.open(a) }
        } else {
            val w = WattsonPlanner.today(Prefs.snapshot(a)).first.firstOrNull() ?: return
            val min = WattsonPlanner.minutesTo(w) ?: return
            if (min > 120 || min < -30) return
            val whenTxt = if (min > 0) "Run in $min min" else "Run now"
            text = "$whenTxt · ${w.name.take(28)} · Start ▶"
            onTap = { WattsonPreRunActivity.open(a, w.eventId) }
        }
        val t = TextView(a).apply {
            this.text = text; setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY_S); setTextColor(GymColors.TEXT); maxLines = 1
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { cornerRadius = ui.dp(10).toFloat(); setColor(0xFF163C2A.toInt()); setStroke(ui.dp(1), GymColors.GOOD) }
            setPadding(ui.dp(12), ui.dp(9), ui.dp(12), ui.dp(9))
            setOnClickListener { onTap() }
        }
        col.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(8) })
    }

    // ======================================================================== settings (hosted by WattsonSettingsActivity)

    fun settings(a: Activity, col: LinearLayout, onChange: () -> Unit) {
        val ui = GymUi(a)

        // talk level per run type
        val t = ui.card(col)
        ui.label(t, "Talk level", "Quiet: safety, rep starts, 30 seconds left, recaps and low cadence. Normal adds band corrections, drift notes, cadence nudges and halfway. Chatty adds praise, numbers, form and recovery notes.")
        for (type in CoachPrefs.TYPES) {
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(6), 0, 0) }
            val lv = TextView(a).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(GymColors.DIM); minWidth = ui.dp(64); gravity = Gravity.END }
            fun show(v: WTalk) { lv.text = v.label }
            row.addView(TextView(a).apply { text = type.label; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTextColor(GymColors.TEXT); minWidth = ui.dp(76) })
            val bar = SeekBar(a).apply {
                max = 2; progress = CoachPrefs.talk(a, type).ordinal
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) { show(WTalk.values()[p]); if (fromUser) CoachPrefs.setTalk(a, type, WTalk.values()[p]) }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
            }
            row.addView(bar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(lv); show(CoachPrefs.talk(a, type))
            t.addView(row)
        }

        // metrics per type
        val m = ui.card(col)
        ui.label(m, "Live screen numbers", "Besides real-time power, which numbers the live screen shows for each run type.")
        for (type in CoachPrefs.TYPES) {
            val on = CoachPrefs.metrics(a, type)
            ui.text(m, type.label, 12.5f, GymColors.DIM, top = 6)
            val chips = CoachPrefs.METRICS.map { (k, label) ->
                ui.chip(label, k in on) { CoachPrefs.setMetrics(a, type, if (k in on) on - k else on + k); onChange() }
            }
            ui.chipRow(m, chips)
        }

        // what you told me
        val w = ui.card(col)
        ui.label(w, "What you told me", "Things you switched off, and what you asked for during runs (\"quieter\" makes that run type one level quieter). ✕ removes one.")
        val mutes = CoachPrefs.mutes(a)
        val told = WattsonCoachConfig.toldList(a)
        if (mutes.isEmpty() && told.isEmpty()) ui.text(w, "Nothing yet.", 13f, GymColors.FAINT, top = 4)
        for (k in mutes) removable(ui, w, CoachPrefs.MUTES.firstOrNull { it.first == k }?.second ?: k) { CoachPrefs.setMutes(a, mutes - k); onChange() }
        for (x in told) removable(ui, w, "${x.type.label}: one level quieter (you said \"${x.what}\")") {
            WattsonCoachConfig.saveTold(a, told - x); onChange()
        }
        ui.button(w, "+ Add") {
            val names = CoachPrefs.MUTES.map { it.second }.toTypedArray()
            val checked = CoachPrefs.MUTES.map { it.first in mutes }.toBooleanArray()
            AlertDialog.Builder(a).setTitle("Switch off").setMultiChoiceItems(names, checked) { _, i, c -> checked[i] = c }
                .setPositiveButton("Save") { _, _ -> CoachPrefs.setMutes(a, CoachPrefs.MUTES.filterIndexed { i, _ -> checked[i] }.map { it.first }.toSet()); onChange() }
                .setNegativeButton("Cancel", null).show()
        }

        // sensors
        val se = ui.card(col)
        ui.label(se, "Sensors", "Stryd (power) and Polar H10 (heart rate, RR, chest motion). Scan with the sensor awake (Stryd: a few steps; H10: strap on and wet).")
        ui.row(se, "Stryd", CoachPrefs.stryd(a)?.let { "${it.second} · ${it.first.takeLast(5)}" } ?: "Not set", if (CoachPrefs.stryd(a) != null) GymColors.GOOD else GymColors.DIM)
        ui.row(se, "Polar H10", CoachPrefs.h10(a)?.let { "${it.second} · ${it.first.takeLast(5)}" } ?: "Not set", if (CoachPrefs.h10(a) != null) GymColors.GOOD else GymColors.DIM)
        ui.smallButtons(se, listOf(
            Triple("Scan for Stryd", false) { pickSensor(a, "Stryd", { it.contains("stryd", true) }) { addr, name -> CoachPrefs.setStryd(a, addr, name); onChange() } },
            Triple("Scan for H10", false) { pickSensor(a, "Polar H10", { it.contains("h10", true) || it.contains("polar", true) }) { addr, name -> CoachPrefs.setH10(a, addr, name); onChange() } },
        ))
        ui.smallButtons(se, listOf(Triple("▶ Test run", true) { testRun(a) }))
        ui.text(se, "Connects your sensors and shows the live screen; Wattson speaks once. Nothing is saved or sent.", 12f, GymColors.FAINT, top = 4)

        // audio
        val au = ui.card(col)
        ui.label(au, "Audio", "Book: your audiobook keeps playing between reps; Wattson pauses it only to speak and it resumes by itself. Fun: push music the whole run. Silence: nothing plays. Push music: audio files in a folder you pick, played during reps (nothing plays without one). Talk to coach uses the microphone, on-device only.")
        val cur = CoachPrefs.audio(a)
        ui.chipRow(au, listOf("book" to "Book", "fun" to "Fun", "silence" to "Silence").map { (k, l) -> ui.chip(l, cur == k) { CoachPrefs.setAudio(a, k); onChange() } })
        ui.row(au, "Push music folder", CoachPrefs.pushFolder(a)?.let { android.net.Uri.parse(it).lastPathSegment?.substringAfterLast(':') ?: "Picked" } ?: "None")
        ui.smallButtons(au, listOfNotNull(
            Triple("Pick folder", false) { pickFolder(a) },
            CoachPrefs.pushFolder(a)?.let { Triple("Clear", false) { CoachPrefs.setPushFolder(a, null); onChange() } },
            Triple(if (a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) "Mic ✓" else "Allow mic", false) {
                a.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            },
        ))

        // ECG per type
        val e = ui.card(col)
        ui.label(e, "ECG", "Record the H10's ECG during runs of this type (for later analysis; uses more battery on the strap).")
        ui.chipRow(e, CoachPrefs.TYPES.map { type -> val on = CoachPrefs.ecg(a, type); ui.chip(type.label, on) { CoachPrefs.setEcg(a, type, !on); onChange() } })

        // HR caps
        val hc = ui.card(col)
        ui.label(hc, "Heart-rate caps", "Wattson warns when heart rate stays over the cap: 30 s in SubT and races, 60 s on easy, long and recovery runs.")
        stepper(ui, hc, "Easy cap", CoachPrefs.easyCap(a)) { CoachPrefs.setEasyCap(a, it); onChange() }
        stepper(ui, hc, "SubT cap", CoachPrefs.subtCap(a)) { CoachPrefs.setSubtCap(a, it); onChange() }

        // Today strip
        val ts = ui.card(col)
        ui.label(ts, "Today")
        val strip = CoachPrefs.showStrip(a)
        ui.chipRow(ts, listOf(ui.chip(if (strip) "Run strip on Today: on" else "Run strip on Today: off", strip) { CoachPrefs.setShowStrip(a, !strip); onChange() }))
    }

    private fun removable(ui: GymUi, parent: LinearLayout, text: String, onRemove: () -> Unit) {
        val r = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(6), 0, 0) }
        r.addView(TextView(ui.a).apply { this.text = text; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTextColor(GymColors.TEXT) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(ui.a).apply { this.text = "✕"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); setTextColor(GymColors.DIM); setPadding(ui.dp(12), 0, ui.dp(4), 0); contentDescription = "Remove"; setOnClickListener { onRemove() } })
        parent.addView(r)
    }

    private fun stepper(ui: GymUi, parent: LinearLayout, label: String, v: Int, set: (Int) -> Unit) {
        val r = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(6), 0, 0) }
        r.addView(TextView(ui.a).apply { text = label; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTextColor(GymColors.TEXT) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        fun btn(t: String, d: Int) = TextView(ui.a).apply { text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); setTextColor(GymColors.TEXT); setPadding(ui.dp(14), ui.dp(4), ui.dp(14), ui.dp(4)); setBackgroundResource(R.drawable.input_bg); setOnClickListener { set(v + d) } }
        r.addView(btn("−", -1))
        r.addView(TextView(ui.a).apply { text = "$v bpm"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTextColor(GymColors.TEXT); minWidth = ui.dp(70); gravity = Gravity.CENTER })
        r.addView(btn("+", 1))
        parent.addView(r)
    }

    private fun pickFolder(a: Activity) {
        runCatching {
            a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION), REQ_FOLDER)
        }.onFailure { GymUi(a).toast("No folder picker on this phone") }
    }

    /** Result of the folder picker: keep read access across restarts and remember it. */
    fun onFolderPicked(a: Activity, data: Intent?) {
        val uri = data?.data ?: return
        runCatching { a.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        CoachPrefs.setPushFolder(a, uri.toString())
    }

    // ======================================================================== Bluetooth scan (main process)

    /** BLE permissions for scanning: Android 12+ nearby devices, older phones location. */
    fun blePerms(): Array<String> = if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun hasBle(ctx: Context) = blePerms().all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** Scans for [seconds] and reports (address, advertised name) of devices whose name passes [match]. */
    @SuppressLint("MissingPermission")
    fun scan(ctx: Context, seconds: Int, match: (String) -> Boolean, done: (List<Pair<String, String>>) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        val scanner = runCatching { (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter?.bluetoothLeScanner }.getOrNull()
        if (scanner == null || !hasBle(ctx)) { main.post { done(emptyList()) }; return }
        val found = LinkedHashMap<String, String>()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult?) {
                val r = result ?: return
                val name = r.scanRecord?.deviceName ?: runCatching { r.device.name }.getOrNull() ?: return
                if (match(name)) found[r.device.address] = name
            }
        }
        runCatching { scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb) }
            .onFailure { main.post { done(emptyList()) }; return }
        main.postDelayed({ runCatching { scanner.stopScan(cb) }; done(found.map { it.key to it.value }) }, seconds * 1000L)
    }

    /** A test run: one open step, live screen, voice; the service keeps and sends nothing when it ends. */
    private fun testRun(a: Activity) {
        if (!hasBle(a)) { a.requestPermissions(blePerms(), REQ_BLE); return }
        val plan = WPlan(null, "Test run", java.time.LocalDate.now().toString(), WRunType.OTHER,
            listOf(WStep(0, WStepKind.OTHER, 3600, null, null, null, label = "Test")), null)
        val st = WattsonPlanner.buildStart(a, plan, "run", false, CoachPrefs.audio(a), null).copy(test = true)
        runCatching { WattsonLink.send(a, WattsonLink.ACTION_START, st.toBundle()) }
            .onFailure { android.widget.Toast.makeText(a, "Couldn't start: ${it.message ?: it.javaClass.simpleName}", android.widget.Toast.LENGTH_LONG).show(); return }
        WattsonLiveActivity.open(a)
    }

    private fun pickSensor(a: Activity, what: String, match: (String) -> Boolean, save: (String?, String?) -> Unit) {
        if (!hasBle(a)) { a.requestPermissions(blePerms(), REQ_BLE); return }
        val wait = AlertDialog.Builder(a).setTitle("Looking for $what…").setMessage("Keep it close and awake.").setNegativeButton("Cancel", null).show()
        scan(a, 8, match) { list ->
            if (a.isFinishing) return@scan
            wait.dismiss()
            if (list.isEmpty()) {
                AlertDialog.Builder(a).setTitle("No $what found").setMessage("Wake it up and try again.")
                    .setNeutralButton("Forget saved") { _, _ -> save(null, null) }.setPositiveButton("OK", null).show()
                return@scan
            }
            AlertDialog.Builder(a).setTitle("Pick your $what")
                .setItems(list.map { "${it.second}  ·  ${it.first.takeLast(8)}" }.toTypedArray()) { _, i -> save(list[i].first, list[i].second) }
                .setNegativeButton("Cancel", null).show()
        }
    }
}

/** The last live state the service broadcast (main process memory; null when no run). */
object WattsonLive {
    @Volatile private var snap: WattsonSnapshot? = null
    @Volatile private var at = 0L

    fun update(s: WattsonSnapshot) { snap = s; at = System.currentTimeMillis() }

    /** The last state, if it arrived in the last 45 s (the service sends one on every change, and at least every 30 s while it runs). */
    fun current(): WattsonSnapshot? = snap?.takeIf { System.currentTimeMillis() - at < 45_000 }
}

/**
 * The briefing's Listen button: offline text-to-speech in the main process. The engine is shut down when the briefing has been read, when
 * Stop is pressed, and when the screen that asked for it closes.
 */
object CoachTts {
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pending: String? = null
    private var host: Activity? = null
    private val main = Handler(Looper.getMainLooper())

    /** Shuts the engine down when the screen that asked for it stops. */
    private val lifecycle = object : android.app.Application.ActivityLifecycleCallbacks {
        override fun onActivityStopped(a: Activity) { if (a === host) shutdown() }
        override fun onActivityDestroyed(a: Activity) { if (a === host) shutdown() }
        override fun onActivityCreated(a: Activity, b: android.os.Bundle?) {}
        override fun onActivityStarted(a: Activity) {}
        override fun onActivityResumed(a: Activity) {}
        override fun onActivityPaused(a: Activity) {}
        override fun onActivitySaveInstanceState(a: Activity, b: android.os.Bundle) {}
    }

    private val done = object : android.speech.tts.UtteranceProgressListener() {
        override fun onStart(id: String?) {}
        override fun onDone(id: String?) { main.post { shutdown() } }
        @Deprecated("Deprecated in Java")
        override fun onError(id: String?) { main.post { shutdown() } }
    }

    fun say(ctx: Context, text: String) {
        if (ctx is Activity && host !== ctx) {
            host?.application?.unregisterActivityLifecycleCallbacks(lifecycle)
            host = ctx
            ctx.application.registerActivityLifecycleCallbacks(lifecycle)
        }
        val t = tts
        if (t != null && ready) { t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "brief"); return }
        pending = text
        if (t == null) tts = TextToSpeech(ctx.applicationContext) { st ->
            ready = st == TextToSpeech.SUCCESS
            if (ready) {
                tts?.language = Locale.US
                tts?.setOnUtteranceProgressListener(done)
                pending?.let { tts?.speak(it, TextToSpeech.QUEUE_FLUSH, null, "brief") }; pending = null
            }
        }
    }

    fun stop() { shutdown() }

    /** Stops and frees the speech engine (a later Listen starts it again). */
    fun shutdown() {
        runCatching { tts?.stop(); tts?.shutdown() }
        tts = null; ready = false; pending = null
        host?.application?.unregisterActivityLifecycleCallbacks(lifecycle)
        host = null
    }
}
