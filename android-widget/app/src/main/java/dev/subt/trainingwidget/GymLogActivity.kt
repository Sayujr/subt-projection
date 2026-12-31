package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The live heart rate for the gym logger, from Wattson in gym mode (the H10): a package-only broadcast every second carrying a
 * [WattsonSnapshot]. Listens on the application context so the heart rate keeps going into the workout while the logger screen is
 * in the background; saved with the workout every 5 s.
 */
object GymLogLive {
    var st: LState? = null
    var lastHr: Int? = null
    var lastHrAt = 0L
    var h10 = "off"
    var onUpdate: (() -> Unit)? = null
    private var rcv: BroadcastReceiver? = null
    private var lastSave = 0L
    private var lastRecvAt = 0L
    private var askedEverySec = false

    fun listen(ctx: Context) {
        if (rcv != null) return
        val app = ctx.applicationContext
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                val js = i?.getStringExtra("json") ?: return
                val snap = runCatching { WattsonSnapshot.fromJson(JSONObject(js)) }.getOrNull() ?: return
                h10 = snap.h10
                val now = System.currentTimeMillis()
                // the heart rate every second while a workout is being logged (asked again when it stopped coming); not asked otherwise
                val want = st?.let { it.endMs == null } == true
                if (want != askedEverySec || (want && now - lastRecvAt > 3_000L)) { WattsonLive.update(snap); WattsonService.view(app, "gym", want); askedEverySec = want }
                lastRecvAt = now
                val hr = snap.sample?.hr
                if (hr != null && hr in 30..250) {
                    lastHr = hr; lastHrAt = now
                    st?.takeIf { it.endMs == null }?.addHr(now, hr)
                }
                if (now - lastSave > 5000) { st?.takeIf { it.endMs == null }?.let { GymLogStore.saveAsync(app, it) }; lastSave = now }
                onUpdate?.invoke()
            }
        }
        rcv = r
        ContextCompat.registerReceiver(app, r, IntentFilter(WattsonLink.ACTION_STATE), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun stop(ctx: Context) {
        rcv?.let { runCatching { ctx.applicationContext.unregisterReceiver(it) } }
        if (rcv != null && askedEverySec) WattsonService.view(ctx.applicationContext, "gym", false)
        askedEverySec = false
        rcv = null
    }

    /** The H10 heart rate from the last 5 s, or null. */
    fun hrNow(now: Long = System.currentTimeMillis()): Int? = lastHr?.takeIf { now - lastHrAt < 5000 }
}

/**
 * Gym logger, Hevy-like: today's planned gym session (or a routine started from the library), exercise cards with
 * SET / PREVIOUS / weight / reps / RPE / ✓, a rest timer with the heart rate coming back down, Jump to any exercise (or add one),
 * exercises in any order. Saved on every change; a crash or a kill is resumed exactly. Finish offers the routine changes (one sheet,
 * a tick per change), then logs the workout in Hevy and uploads the heart rate to intervals.icu: see [GymLogSend].
 */
class GymLogActivity : Activity() {
    companion object {
        const val EXTRA_ROUTINE = "routine"
        const val EXTRA_EVENT = "event"
        const val EXTRA_RUN = "fromRun"
        const val EXTRA_HINT = "hint"

        /**
         * [routineId]: the Hevy routine (null: today's planned gym event picks it). [eventId]: the intervals.icu event to pair with (null: today's
         * planned gym event). [fromRun]: the gym break inside a run. [hint]: a routine to use only when today's event names none.
         */
        fun open(ctx: Context, routineId: String?, eventId: Long?, fromRun: Boolean, hint: String? = null) {
            val i = Intent(ctx, GymLogActivity::class.java).putExtra(EXTRA_RUN, fromRun)
            if (hint != null) i.putExtra(EXTRA_HINT, hint)
            if (routineId != null) i.putExtra(EXTRA_ROUTINE, routineId)
            if (eventId != null) i.putExtra(EXTRA_EVENT, eventId)
            if (ctx !is Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
        }
    }

    private lateinit var ui: GymUi
    private lateinit var top: LinearLayout
    private lateinit var col: LinearLayout
    private lateinit var sv: ScrollView
    private lateinit var bottom: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private var lib: HevyLib.Lib? = null
    private var prev: Map<String, List<PSet>> = emptyMap()
    private var templates: List<Pair<String, String>> = emptyList()
    private var jumpOpen = false
    private var jumpQ = ""
    private var tvClock: TextView? = null
    private var tvHr: TextView? = null
    private var restText: TextView? = null
    private var logging = false
    private var finishedScreen = false
    private val errors = HashMap<String, String>()
    private var busy = false
    private var sheetShowing = false
    private val st get() = GymLogLive.st
    /** Today's gym: its bar, plates and your warm-up steps (read again at every redraw). */
    private var rig: WarmRig = WarmupStore.defaultRig()
    private var visible = false
    private val onLive: () -> Unit = { if (visible) runOnUiThread { tickViews() } }
    /** The 1 s clock: runs only while the screen is visible (stopped in onStop, started again in onStart). */
    private val tickR = object : Runnable {
        override fun run() { if (isFinishing) return; tickViews(); handler.postDelayed(this, 1000) }
    }

    override fun onStart() {
        super.onStart()
        visible = true
        if (logging) { handler.removeCallbacks(tickR); handler.post(tickR) }
    }

    override fun onStop() {
        visible = false
        handler.removeCallbacks(tickR)
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        val root = FrameLayout(this).apply { fitsSystemWindows = true; setBackgroundColor(0xFF0E1118.toInt()) }
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        top = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(4)) }
        sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(40)) }
        sv.addView(col)
        bottom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(top)
        page.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        page.addView(bottom)
        root.addView(page)
        setContentView(root)
        GymLogLive.listen(this)
        GymLogLive.onUpdate = onLive
        begin()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (GymLogLive.onUpdate === onLive) GymLogLive.onUpdate = null
        st?.let { if (it.endMs == null) GymLogStore.saveAsync(this, it) }
        super.onDestroy()
    }

    // ---------------------------------------------------------------- start / resume

    private fun begin() {
        val mem = GymLogLive.st
        val saved = mem ?: GymLogStore.load(this)
        if (saved != null) {
            // a finished workout from an earlier day whose sending is all done: put away
            val allDone = saved.endMs != null && saved.hevyState in setOf("done", "skip") && saved.icuState in setOf("done", "skip", "undone") && saved.routineState in setOf("done", "skip", "undone")
            if (allDone && (GymLogStore.dateOf(saved.startMs) != LocalDate.now().toString() || intent?.hasExtra(EXTRA_ROUTINE) == true)) {
                GymLogStore.clear(this); GymLogLive.st = null; startNew(); return
            }
            // read back after the app was killed: a part that was on its way has an unknown outcome now
            if (mem == null) {
                if (saved.hevyState == "pending") saved.hevyState = "unknown"
                if (saved.icuState == "pending") saved.icuState = "unknown"
                if (saved.routineState == "pending") saved.routineState = "failed"
                if (saved.routineState == "asking") saved.routineState = ""
            }
            GymLogLive.st = saved
            if (saved.endMs != null) { loadSide(); showDone(); return }
            if (mem != null) { loadSide(); startLogging(); return }
            showResume(saved)
            return
        }
        startNew()
    }

    private fun message(title: String, text: String) {
        logging = false
        top.removeAllViews(); col.removeAllViews(); bottom.removeAllViews()
        ui.header(top, title, "")
        ui.text(col, text, 14f, GymColors.DIM, top = 6)
        ui.button(col, "Close") { finish() }
    }

    private fun showResume(s: LState) {
        logging = false
        top.removeAllViews(); col.removeAllViews(); bottom.removeAllViews()
        ui.header(top, "Workout in progress", s.routineTitle)
        val c = ui.card(col)
        val started = Instant.ofEpochMilli(s.startMs).atZone(ZoneId.systemDefault())
        ui.text(c, s.routineTitle, 18f, GymColors.TEXT, bold = true)
        ui.text(c, "Started ${started.format(DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.US))} · ${GymLogCalc.clock(s.elapsedSec(System.currentTimeMillis()))} · ${s.doneSets} / ${s.totalSets} sets",
            13f, GymColors.DIM, top = 2)
        ui.button(c, "▶  Resume", primary = true) { loadSide(); startLogging() }
        ui.button(c, "Discard this workout") { confirmDiscard() }
    }

    private fun confirmDiscard() {
        AlertDialog.Builder(this).setTitle("Discard this workout?").setMessage("Nothing is sent to Hevy or intervals.icu.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Discard") { _, _ ->
                val s = st
                if (s != null && !s.fromRun) runCatching { WattsonLink.send(this, WattsonLink.ACTION_END) }
                GymLogLive.st = null
                GymLogStore.clear(this)
                finish()
            }.show()
    }

    /** Reads the routine and the history the logger needs (off the main thread), then redraws. */
    private fun loadSide() {
        val app = applicationContext
        Thread {
            val key = SecureKey.loadHevy(app)
            val l = HevyLib.cached(app) ?: key?.let { k -> runCatching { HevyLib.fetch(app, k) }.getOrNull() }
            val p = runCatching { HevyLib.previous(app, l) }.getOrDefault(emptyMap())
            val t = if (key != null) runCatching { GymHevy.templates(app, HevyApi(key)) }.getOrDefault(emptyList()) else emptyList()
            runOnUiThread { lib = l; prev = p; templates = t; if (logging && !isFinishing) render() }
        }.start()
    }

    private fun startNew() {
        message("Gym", "Getting today's workout…")
        val app = applicationContext
        val routineArg = intent?.getStringExtra(EXTRA_ROUTINE)
        val eventArg = if (intent?.hasExtra(EXTRA_EVENT) == true) intent.getLongExtra(EXTRA_EVENT, 0L).takeIf { it > 0 } else null
        val fromRun = intent?.getBooleanExtra(EXTRA_RUN, false) == true
        val hint = intent?.getStringExtra(EXTRA_HINT)
        Thread {
            val key = SecureKey.loadHevy(app)
            if (key == null) { runOnUiThread { message("Gym", "Add your Hevy key in Settings first: the logger reads your routines from Hevy.") }; return@Thread }
            var l = HevyLib.cached(app)
            if (l == null || System.currentTimeMillis() - l.at > 10 * 60_000L) l = runCatching { HevyLib.fetch(app, key) }.getOrNull() ?: l
            val creds = Prefs.credentials(app)
            val ev: JSONObject? = when {
                eventArg != null && creds != null -> runCatching { GymIcu(creds).getEvent(eventArg) }.getOrNull()
                else -> HevyLib.todayGymEvent(app)
            }
            val evId = eventArg ?: ev?.optLong("id")?.takeIf { it > 0 }
            val rid = routineArg ?: GymLogCalc.routineIdIn(ev?.optString("description"))
                ?: ev?.let { e -> l?.let { GymLogCalc.matchRoutine(e.optString("name"), it.routines.map { r -> r.id to r.title }) } }
                ?: hint?.takeIf { ev != null }
            if (rid == null) {
                runOnUiThread {
                    message("Gym", if (ev == null) "No gym session in today's intervals.icu calendar. Plan one from Calendar › Library › Hevy, or tap Start now on a routine there."
                    else "Couldn't tell which Hevy routine “${ev.optString("name")}” is. Start it from Calendar › Library › Hevy (Start now), or plan the routine on today from there.")
                }
                return@Thread
            }
            val r = l?.routines?.firstOrNull { it.id == rid } ?: HevyLib.routineFresh(app, rid)
            if (r == null) { runOnUiThread { message("Gym", "Couldn't read that routine from Hevy. Check the connection and try again.") }; return@Thread }
            val p = runCatching { HevyLib.previous(app, l) }.getOrDefault(emptyMap())
            val t = runCatching { GymHevy.templates(app, HevyApi(key)) }.getOrDefault(emptyList())
            // warm-up sets you saved for this session, if any
            val warm = runCatching { WarmupStore.find(app, LocalDate.now(), evId, r.id) }.onFailure { DebugLog.error("gym log: reading the saved warm-up sets failed", it) }.getOrNull()
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (GymLogLive.st != null) { begin(); return@runOnUiThread }
                lib = l; prev = p; templates = t
                val s = GymLogCalc.start(r.id, r.title, evId, fromRun, System.currentTimeMillis(), r.plan)
                val warmed = WarmupPlan.applyTo(s, warm)
                GymLogLive.st = s
                GymLogStore.save(this, s)
                DebugLog.decision(app, "gym log: started '${r.title}' (routine ${r.id}, event $evId, fromRun=$fromRun, saved warm-ups for $warmed exercises)")
                startLogging()
            }
        }.start()
    }

    private fun startLogging() {
        val s = st ?: return
        if (!s.fromRun) runCatching { WattsonLink.send(this, WattsonLink.ACTION_GYM_HR) }.onFailure { DebugLog.error("gym log: starting the heart rate failed", it) }
        logging = true
        render()
        handler.removeCallbacksAndMessages(null)
        if (visible) handler.post(tickR)
    }

    private fun save() { st?.let { GymLogStore.saveAsync(this, it) } }

    // ---------------------------------------------------------------- the logger

    private fun tv(t: CharSequence, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    private fun pill(t: String, color: Int, filled: Boolean = false, f: () -> Unit) = tv(t, 13f, if (filled) 0xFF0B0E13.toInt() else color, bold = true).apply {
        gravity = Gravity.CENTER; setPadding(ui.dp(12), ui.dp(7), ui.dp(12), ui.dp(7))
        background = GradientDrawable().apply { cornerRadius = ui.dp(10).toFloat(); if (filled) setColor(color) else setStroke(ui.dp(1), color) }
        setOnClickListener { f() }
    }

    private fun hrText(): String {
        val hr = GymLogLive.hrNow()
        return if (hr != null) "♥ $hr" else if (st?.fromRun == true) "♥ –" else "♥ – · H10 ${GymLogLive.h10}"
    }

    private fun clockText(s: LState) = "${GymLogCalc.clock(s.elapsedSec(System.currentTimeMillis()))} · ${s.doneSets} / ${s.totalSets} sets"

    private fun render() {
        val s = st ?: return
        if (s.endMs != null) { showDone(); return }
        finishedScreen = false
        rig = WarmupStore.rig(this, LocalDate.now())
        val y = sv.scrollY
        top.removeAllViews(); col.removeAllViews()
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(tv("‹", 28f, GymColors.TEXT).apply { setPadding(ui.dp(4), 0, ui.dp(12), 0); setOnClickListener { finish() } })
        val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        t.addView(tv(s.routineTitle.ifBlank { "Gym" }, 18f, GymColors.TEXT, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        tvClock = tv(clockText(s), 13f, GymColors.DIM).also { t.addView(it) }
        head.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        tvHr = tv(hrText(), 18f, GymColors.HEART, bold = true).also { head.addView(it) }
        top.addView(head)
        val acts = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(8), 0, ui.dp(4)) }
        fun add(v: View) = acts.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ui.dp(8) })
        add(pill(if (jumpOpen) "Jump ▴" else "Jump ▾", GymColors.LINK) { jumpOpen = !jumpOpen; render(); if (jumpOpen) sv.post { sv.scrollTo(0, 0) } })
        add(pill("Finish", GymColors.GOOD, filled = true) { askFinish() })
        add(pill("Discard", GymColors.FAINT) { confirmDiscard() })
        top.addView(acts)
        if (jumpOpen) jumpPanel(s)
        for (e in s.exercises) exerciseCard(s, e)
        ui.text(col, "+ Add an exercise", 15f, GymColors.LINK, bold = true, top = 8).apply {
            setPadding(0, ui.dp(10), 0, ui.dp(10)); setOnClickListener { jumpOpen = true; render(); sv.post { sv.scrollTo(0, 0) } }
        }
        restBar()
        if (!jumpOpen) sv.post { sv.scrollTo(0, y) }
    }

    /** Clock, heart rate and the rest bar, once a second (no redraw of the cards, so typing isn't interrupted). */
    private fun tickViews() {
        val s = st ?: return
        if (!logging || s.endMs != null) return
        tvClock?.text = clockText(s)
        tvHr?.text = hrText()
        val now = System.currentTimeMillis()
        if (s.restKey != null && now >= s.restUntilMs) {
            GymLogCalc.endRest(s, now)
            save()
            window.decorView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            render()
            return
        }
        if (s.restKey != null) restText?.text = restLine(s, now)
    }

    private fun restLine(s: LState, now: Long): String {
        val left = ((s.restUntilMs - now + 999) / 1000).toInt().coerceAtLeast(0)
        val hr = GymLogLive.hrNow(now)
        val peak = s.ex(s.restKey ?: "")?.sets?.getOrNull(s.restSet)?.hrPeak
        return "Rest ${GymLogCalc.clock(left)} left" + when {
            hr != null && peak != null && hr < peak -> " · HR back to $hr (from $peak)"
            hr != null -> " · HR $hr"
            else -> ""
        }
    }

    private fun restBar() {
        bottom.removeAllViews(); restText = null
        val s = st ?: return
        if (s.restKey == null) return
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(14), ui.dp(10), ui.dp(10), ui.dp(10))
            background = GradientDrawable().apply { setColor(0xFF1E2A3E.toInt()) }
        }
        restText = tv(restLine(s, System.currentTimeMillis()), 14f, GymColors.TEXT, bold = true).also { bar.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
        fun b(t: String, f: () -> Unit) = bar.addView(tv(t, 13f, GymColors.LINK, bold = true).apply { setPadding(ui.dp(8), ui.dp(6), ui.dp(8), ui.dp(6)); setOnClickListener { f() } })
        b("−15") { s.restUntilMs = maxOf(System.currentTimeMillis(), s.restUntilMs - 15_000); save(); tickViews() }
        b("+15") { s.restUntilMs += 15_000; save(); tickViews() }
        b("Skip") { GymLogCalc.endRest(s, System.currentTimeMillis()); save(); render() }
        bottom.addView(bar)
    }

    private fun prevText(e: LEx, i: Int): String {
        val list = prev[e.templateId] ?: return "–"
        val work = list.filter { !it.warmup }
        val s = (if (e.sets.getOrNull(i)?.warmup == true) list.filter { it.warmup }.getOrNull(e.sets.take(i).count { it.warmup }) else work.getOrNull(e.sets.take(i).count { !it.warmup })) ?: return "–"
        val w = s.kg?.takeIf { it > 0 }?.let { GymLogCalc.lbNum(it) }
        return if (e.timed) "${s.secs ?: s.reps ?: 0} s" + (w?.let { " @ $it" } ?: "") else (w?.let { "$it × " } ?: "") + "${s.reps ?: s.secs ?: 0}"
    }

    private fun watcher(f: (String) -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
        override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: Editable?) { f(s?.toString().orEmpty()) }
    }

    private fun numBox(value: String, hint: String, decimal: Boolean, done: Boolean, onChange: (String) -> Unit) = EditText(this).apply {
        setText(value); this.hint = hint; setTextColor(GymColors.TEXT); setHintTextColor(GymColors.FAINT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); gravity = Gravity.CENTER; setSingleLine(); setSelectAllOnFocus(true)
        inputType = if (decimal) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL else InputType.TYPE_CLASS_NUMBER
        background = GradientDrawable().apply { cornerRadius = ui.dp(8).toFloat(); setColor(if (done) 0xFF1F3B2C.toInt() else 0xFF232938.toInt()) }
        setPadding(ui.dp(2), ui.dp(6), ui.dp(2), ui.dp(6))
        addTextChangedListener(watcher(onChange))
    }

    private fun cell(parent: LinearLayout, v: View, w: Float) = parent.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w).apply { marginEnd = ui.dp(4) })

    private val W = floatArrayOf(0.55f, 1.5f, 1.15f, 1.0f, 0.8f, 0.7f)

    private fun exerciseCard(s: LState, e: LEx) {
        val c = ui.card(col)
        c.tag = "ex_${e.key}"
        val h = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        h.addView(tv(e.title, 16f, GymColors.LINK, bold = true).apply { maxLines = 2 }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        h.addView(tv("${e.doneCount} / ${e.sets.size}" + if (e.complete) " ✓" else "", 13f, if (e.complete) GymColors.GOOD else GymColors.DIM, bold = e.complete))
        c.addView(h)
        val gear = WarmupPlan.gear(e)
        val sub = listOfNotNull(if (!e.inRoutine) "added today" else null, "rest ${GymLogCalc.clock(e.rest)}",
            if (gear == WarmupPlan.Gear.BAR) "plates each side of a ${Plates.num(rig.barLb)} lb bar" else null, e.notes.takeIf { it.isNotBlank() })
        c.addView(tv(sub.joinToString(" · "), 12f, GymColors.FAINT).apply {
            setPadding(0, ui.dp(2), 0, ui.dp(6))
            setOnClickListener {
                val opts = listOf(30, 45, 60, 90, 120, 150, 180, 240, 300)
                AlertDialog.Builder(this@GymLogActivity).setTitle("Rest after each set").setItems(opts.map { GymLogCalc.clock(it) }.toTypedArray()) { _, i -> e.rest = opts[i]; save(); render() }.show()
            }
        })
        val labels = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("SET", "PREVIOUS", "LB", if (e.timed) "SEC" else "REPS", "RPE", "✓").forEachIndexed { i, l ->
            cell(labels, tv(l, 10.5f, GymColors.FAINT).apply { gravity = Gravity.CENTER; letterSpacing = 0.06f }, W[i])
        }
        c.addView(labels)
        var work = 0
        e.sets.forEachIndexed { i, set ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(3), 0, ui.dp(3)) }
            if (set.done) row.background = GradientDrawable().apply { cornerRadius = ui.dp(8).toFloat(); setColor(0xFF16301F.toInt()) }
            val label = if (set.warmup) "W" else "${++work}"
            cell(row, tv(label, 14f, if (set.warmup) GymColors.WARN else GymColors.TEXT, bold = true).apply {
                gravity = Gravity.CENTER
                setOnClickListener { setMenu(e, i) }
            }, W[0])
            cell(row, tv(prevText(e, i), 12.5f, GymColors.DIM).apply { gravity = Gravity.CENTER; maxLines = 1 }, W[1])
            // a barbell set: the plates for each side, following the weight as you type; tap the line (or the row) for the picture
            val plates = if (gear == WarmupPlan.Gear.BAR) tv("", 12f, GymColors.DIM).apply {
                gravity = Gravity.END; setPadding(ui.dp(6), 0, ui.dp(8), ui.dp(3)); setOnClickListener { WarmupViews.platesDialog(this@GymLogActivity, ui, set.kg, rig) }
            } else null
            fun showPlates() {
                val l = Plates.forKg(set.kg, rig.barLb, rig.plates)
                plates?.text = l?.let { Plates.text(it) } ?: ""
                plates?.setTextColor(if (l != null && !l.exact) GymColors.WARN else GymColors.DIM)
                plates?.visibility = if (l == null) View.GONE else View.VISIBLE
            }
            showPlates()
            if (plates != null) row.setOnClickListener { WarmupViews.platesDialog(this, ui, set.kg, rig) }
            cell(row, numBox(set.kg?.let { GymLogCalc.lbNum(it) } ?: "", "lb", true, set.done) { v ->
                set.kg = v.replace(',', '.').toDoubleOrNull()?.let { GymLogCalc.kg(it) }; showPlates(); save()
            }, W[2])
            val repVal = if (e.timed) set.secs ?: set.reps else set.reps
            cell(row, numBox(repVal?.toString() ?: "", if (e.timed) "s" else "reps", false, set.done) { v ->
                val n = v.trim().toIntOrNull()
                if (e.timed) set.secs = n else set.reps = n
                save()
            }, W[3])
            cell(row, tv(GymLogCalc.rpeText(set.rpe), 14f, if (set.rpe != null) GymColors.TEXT else GymColors.FAINT).apply {
                gravity = Gravity.CENTER; setPadding(0, ui.dp(6), 0, ui.dp(6))
                background = GradientDrawable().apply { cornerRadius = ui.dp(8).toFloat(); setColor(0xFF232938.toInt()) }
                setOnClickListener {
                    val opts = listOf("–") + GymLogCalc.RPES.map { GymLogCalc.rpeText(it) }
                    AlertDialog.Builder(this@GymLogActivity).setTitle("RPE").setItems(opts.toTypedArray()) { _, k ->
                        set.rpe = if (k == 0) null else GymLogCalc.RPES[k - 1]; save(); render()
                    }.show()
                }
            }, W[4])
            cell(row, tv(if (set.done) "✓" else "○", 18f, if (set.done) GymColors.GOOD else GymColors.DIM, bold = true).apply {
                gravity = Gravity.CENTER; setPadding(0, ui.dp(4), 0, ui.dp(4))
                background = GradientDrawable().apply { cornerRadius = ui.dp(8).toFloat(); if (set.done) setColor(0xFF2B6E47.toInt()) else setStroke(ui.dp(1), 0xFF3A4150.toInt()) }
                setOnClickListener { tick(s, e, i) }
            }, W[5])
            c.addView(row)
            if (plates != null) c.addView(plates)
            val peak = set.hrPeak; val after = set.hrAfterRest
            if (set.done && peak != null && after != null) c.addView(tv("♥ $peak → $after (${after - peak}) in ${GymLogCalc.clock(set.restTakenSec ?: 0)}", 11.5f, GymColors.HEART).apply {
                setPadding(ui.dp(6), 0, 0, ui.dp(2))
            })
        }
        c.addView(tv("+ Add set", 13.5f, GymColors.LINK, bold = true).apply {
            setPadding(0, ui.dp(8), 0, ui.dp(2))
            setOnClickListener {
                val last = e.sets.lastOrNull { !it.warmup } ?: e.sets.lastOrNull()
                e.sets.add(LSet("normal", last?.kg, last?.reps, last?.secs)); save(); render()
            }
        })
        if (WarmupPlan.canSuggest(e) && WarmupPlan.suggest(WarmupPlan.topKg(e), gear, e.title, rig).isNotEmpty()) c.addView(tv("+ Warm-up sets: use suggestion", 13.5f, GymColors.WARN, bold = true).apply {
            setPadding(0, ui.dp(8), 0, ui.dp(2))
            setOnClickListener {
                // worked out again: the weight may have been typed since
                val sets = WarmupPlan.suggest(WarmupPlan.topKg(e), gear, e.title, rig)
                if (sets.isEmpty()) ui.toast("No warm-up sets fit under this weight") else { WarmupPlan.insert(s, e, sets); save(); render() }
            }
        })
    }

    private fun setMenu(e: LEx, i: Int) {
        val set = e.sets.getOrNull(i) ?: return
        val items = arrayOf(if (set.warmup) "Make it a working set" else "Make it a warm-up set", "Remove this set")
        AlertDialog.Builder(this).setTitle("Set ${i + 1} · ${e.title}").setItems(items) { _, k ->
            when (k) {
                0 -> set.type = if (set.warmup) "normal" else "warmup"
                1 -> {
                    val s = st
                    if (s != null && s.restKey == e.key) { if (s.restSet == i) { s.restKey = null; s.restSet = -1; s.restUntilMs = 0 } else if (s.restSet > i) s.restSet-- }
                    e.sets.removeAt(i)
                    if (e.doneCount == 0) s?.order?.remove(e.key)
                }
            }
            save(); render()
        }.setNegativeButton("Cancel", null).show()
    }

    private fun tick(s: LState, e: LEx, i: Int) {
        val now = System.currentTimeMillis()
        val set = e.sets.getOrNull(i) ?: return
        currentFocus?.clearFocus()
        if (!set.done) {
            // a rest still running ends now: its heart rate drop goes on the set before
            if (s.restKey != null) GymLogCalc.endRest(s, now)
            GymLogCalc.tick(s, e.key, i, true, now)
        } else GymLogCalc.tick(s, e.key, i, false, now)
        // keeps the gym session from stopping itself for lack of activity
        if (!s.fromRun) WattsonService.gymSet(this)
        save(); render()
    }

    // ---------------------------------------------------------------- jump

    private fun jumpTo(key: String) {
        jumpOpen = false; render()
        sv.post { col.findViewWithTag<View>("ex_$key")?.let { v -> sv.smoothScrollTo(0, v.top - ui.dp(6)) } }
    }

    private fun jumpPanel(s: LState) {
        val c = ui.card(col)
        val search = CalSheet.input(this, ui, jumpQ, "Jump to an exercise, or add one")
        c.addView(search)
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        c.addView(results)
        fun fill() {
            results.removeAllViews()
            val q = jumpQ.trim()
            if (q.isEmpty()) return
            for (e in s.exercises.filter { it.title.contains(q, true) }) results.addView(resultRow(e.title, "Jump here", GymColors.LINK) { jumpTo(e.key) })
            val have = s.exercises.map { it.templateId }.toSet()
            val add = templates.filter { it.first !in have && it.second.contains(q, true) }.sortedBy { it.second.length }.take(15)
            for ((id, title) in add) results.addView(resultRow(title, "+ Add", GymColors.GOOD) {
                val p = prev[id].orEmpty()
                val timed = p.isNotEmpty() && p.all { it.secs != null && it.reps == null }
                val ex = GymLogCalc.added(s, id, title, timed, p)
                s.exercises.add(ex); jumpQ = ""; save(); jumpTo(ex.key)
            })
            if (results.childCount == 0) results.addView(tv(if (templates.isEmpty()) "Hevy's exercise list isn't loaded yet" else "Nothing matches", 12.5f, GymColors.FAINT).apply { setPadding(0, ui.dp(6), 0, 0) })
        }
        search.addTextChangedListener(watcher { jumpQ = it; fill() })
        fill()
        ui.text(c, "WHOLE ROUTINE", 11f, GymColors.DIM, top = 10).apply { letterSpacing = 0.08f }
        val next = s.nextInOrder()
        for (e in s.exercises) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(8), 0, ui.dp(8)) }
            r.addView(tv(e.title + if (!e.inRoutine) " · added" else "", 14f, GymColors.TEXT).apply { maxLines = 2 }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
            right.addView(tv("${e.doneCount} / ${e.sets.size}" + if (e.complete) " ✓" else "", 13.5f, if (e.complete) GymColors.GOOD else GymColors.DIM, bold = e.complete).apply { gravity = Gravity.END })
            if (next === e) right.addView(tv("Next in order", 10.5f, GymColors.LINK).apply { gravity = Gravity.END })
            r.addView(right)
            r.setOnClickListener { jumpTo(e.key) }
            c.addView(r)
        }
    }

    private fun resultRow(title: String, action: String, color: Int, f: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(8), 0, ui.dp(8))
        addView(tv(title, 14f, GymColors.TEXT).apply { maxLines = 2 }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(tv(action, 13.5f, color, bold = true))
        setOnClickListener { f() }
    }

    // ---------------------------------------------------------------- finish

    private fun askFinish() {
        val s = st ?: return
        if (s.doneSets == 0) {
            AlertDialog.Builder(this).setTitle("Nothing ticked yet").setMessage("Tick the sets you did first, or discard this workout.")
                .setPositiveButton("OK", null).setNeutralButton("Discard") { _, _ -> confirmDiscard() }.show()
            return
        }
        val left = s.totalSets - s.doneSets
        AlertDialog.Builder(this).setTitle("Finish workout?")
            .setMessage(if (left > 0) "$left sets aren't ticked: they're left out of what goes to Hevy." else "All ${s.totalSets} sets ticked.")
            .setNegativeButton("Keep going", null)
            .setPositiveButton("Finish") { _, _ -> finishWorkout() }.show()
    }

    private fun finishWorkout() {
        val s = st ?: return
        val now = System.currentTimeMillis()
        if (s.restKey != null) GymLogCalc.endRest(s, now)
        s.endMs = now
        if (s.fromRun) s.icuState = "skip"
        GymLogStore.save(this, s)
        if (!s.fromRun) runCatching { WattsonLink.send(this, WattsonLink.ACTION_END) }
        logging = false
        handler.removeCallbacksAndMessages(null)
        bottom.removeAllViews()
        val ch = if (s.routineId != null) GymLogCalc.changes(s) else emptyList()
        if (ch.any { it.tickable }) changesSheet(s, ch, onlyRoutine = false)
        else { if (s.routineState.isEmpty()) s.routineState = "skip"; send(s, null) }
    }

    /** ONE sheet: "Changes to <routine>": the new order (its own tick), a tick per change, skipped exercises listed but kept. */
    private fun changesSheet(s: LState, ch: List<GymLogCalc.Change>, onlyRoutine: Boolean) {
        if (sheetShowing) return
        sheetShowing = true
        if (s.routineState == "") { s.routineState = "asking"; GymLogStore.save(this, s) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(16)) }
        val sc = ScrollView(this).apply { addView(box) }
        box.addView(tv("Changes to ${s.routineTitle}", 18f, GymColors.TEXT, bold = true))
        box.addView(tv("Tick what should go into the routine for next time. The workout itself goes to Hevy exactly as you did it either way.", 12.5f, GymColors.DIM).apply { setPadding(0, ui.dp(4), 0, ui.dp(8)) })
        lateinit var saveBtn: TextView
        val title = s.routineTitle
        val warm = ch.filter { it.kind == GymLogCalc.Kind.WARMUP }
        fun count() = ch.count { it.tickable && it.ticked }
        fun refreshBtn() { val n = count(); saveBtn.text = if (n > 0) "Save $n change${if (n == 1) "" else "s"} to $title" else if (warm.isNotEmpty()) "Done, change nothing in $title" else "Nothing ticked" }
        fun tickBox(c: GymLogCalc.Change) = tv(if (c.ticked) "☑" else "☐", 20f, if (c.ticked) GymColors.GOOD else GymColors.DIM).apply { setPadding(0, 0, ui.dp(10), 0) }
        for (c in ch) {
            if (c.kind == GymLogCalc.Kind.WARMUP) continue   // asked together, below
            if (c.kind == GymLogCalc.Kind.ORDER) {
                val item = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(10))
                    background = GradientDrawable().apply { cornerRadius = ui.dp(10).toFloat(); setColor(0xFF1E232E.toInt()) }
                }
                val hr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                val tb = tickBox(c); hr.addView(tb)
                hr.addView(tv("New order", 15f, GymColors.TEXT, bold = true))
                item.addView(hr)
                val cols = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(6), 0, 0) }
                val usual = GymLogCalc.usualOrder(s); val today = GymLogCalc.todayOrder(s)
                fun column(head: String, keys: List<String>, mark: Boolean) = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(tv(head.uppercase(), 10.5f, GymColors.FAINT).apply { letterSpacing = 0.06f })
                    keys.forEachIndexed { i, k ->
                        val moved = usual.indexOf(k) != today.indexOf(k)
                        val name = s.plan.firstOrNull { it.key == k }?.title ?: k
                        addView(tv("${i + 1}. $name", 12.5f, if (moved && mark) GymColors.WARN else if (moved) GymColors.TEXT else GymColors.DIM, bold = moved && mark).apply { setPadding(0, ui.dp(2), ui.dp(6), 0) })
                    }
                }
                cols.addView(column("Usual", usual, false), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                cols.addView(column("Today", today, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                item.addView(cols)
                item.setOnClickListener { c.ticked = !c.ticked; tb.text = if (c.ticked) "☑" else "☐"; tb.setTextColor(if (c.ticked) GymColors.GOOD else GymColors.DIM); refreshBtn() }
                box.addView(item, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(8) })
                continue
            }
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(8), 0, ui.dp(8)) }
            if (c.tickable) {
                val tb = tickBox(c); row.addView(tb)
                row.addView(tv(c.text, 14f, GymColors.TEXT), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.setOnClickListener { c.ticked = !c.ticked; tb.text = if (c.ticked) "☑" else "☐"; tb.setTextColor(if (c.ticked) GymColors.GOOD else GymColors.DIM); refreshBtn() }
            } else row.addView(tv("•  " + c.text, 13.5f, GymColors.DIM), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            box.addView(row)
        }
        if (warm.isNotEmpty()) box.addView(WarmupViews.keepCard(this, ui, warm) { refreshBtn() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) })
        lateinit var dlg: AlertDialog
        saveBtn = tv("", 15f, 0xFF0B0E13.toInt(), bold = true).apply {
            gravity = Gravity.CENTER; setPadding(ui.dp(12), ui.dp(14), ui.dp(12), ui.dp(14))
            background = GradientDrawable().apply { cornerRadius = ui.dp(12).toFloat(); setColor(GymColors.GOOD) }
            setOnClickListener {
                dlg.dismiss(); sheetShowing = false
                val on = ch.filter { it.tickable && it.ticked }
                if (on.isEmpty()) { s.routineState = "skip"; send(s, null, onlyRoutine) }
                else { s.routineState = "pending"; send(s, ch, onlyRoutine) }
            }
        }
        refreshBtn()
        box.addView(saveBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(12) })
        box.addView(tv("Keep $title as it was", 15f, GymColors.TEXT).apply {
            gravity = Gravity.CENTER; setPadding(ui.dp(12), ui.dp(14), ui.dp(12), ui.dp(14))
            background = GradientDrawable().apply { cornerRadius = ui.dp(12).toFloat(); setStroke(ui.dp(1), 0xFF464E60.toInt()) }
            setOnClickListener { dlg.dismiss(); sheetShowing = false; s.routineState = "skip"; send(s, null, onlyRoutine) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) })
        dlg = CalSheet.show(this, ui, sc, 0.85f)
        dlg.setCancelable(false)
        showDone()
    }

    /** Runs what's still to do after Finish, each part on its own; [ch]: the routine changes (ticked ones are saved). */
    private fun send(s: LState, ch: List<GymLogCalc.Change>?, onlyRoutine: Boolean = false) {
        if (PreviewStore.active(this)) showDone()   // what is still to send stays on the page if you say no
        PreviewAsk.gate(this) { sendNow(s, ch, onlyRoutine) }
    }

    private fun sendNow(s: LState, ch: List<GymLogCalc.Change>?, onlyRoutine: Boolean) {
        if (busy) return
        busy = true
        val app = applicationContext
        val newPlan = ch?.let { GymLogCalc.apply(s, it) }
        val texts = ch?.filter { it.tickable && it.ticked }?.map { it.text }.orEmpty()
        val doHevy = !onlyRoutine && s.hevyState in setOf("", "failed", "unknown")
        val doIcu = !onlyRoutine && s.icuState in setOf("", "failed", "unknown")
        val icuRetry = s.icuState == "unknown"
        if (doHevy) s.hevyState = "pending"
        if (doIcu) s.icuState = "pending"
        GymLogStore.save(this, s)
        showDone()
        Thread {
            PreviewAsk.agree()   // asked on the page before this
            fun outcome(e: Throwable) = if (FixWrite.refused(e) || e is IllegalStateException) "failed" else "unknown"
            if (s.routineState == "pending" && newPlan != null) {
                runCatching { GymLogSend.saveRoutine(app, s, newPlan, texts) }
                    .onSuccess { r -> s.routineState = "done"; s.routineRecId = r.id; errors.remove("routine") }
                    .onFailure { e -> s.routineState = "failed"; errors["routine"] = ErrText.shown("GymLogActivity", e) }
                GymLogStore.save(app, s); runOnUiThread { showDone() }
            }
            if (doHevy) {
                runCatching { GymLogSend.postHevy(app, s) }
                    .onSuccess { id -> s.hevyState = "done"; s.hevyId = id; errors.remove("hevy") }
                    .onFailure { e -> s.hevyState = outcome(e); errors["hevy"] = ErrText.shown("GymLogActivity", e) }
                GymLogStore.save(app, s); runOnUiThread { showDone() }
            }
            if (doIcu) {
                runCatching { GymLogSend.uploadIcu(app, s, icuRetry) }
                    .onSuccess { r -> s.icuState = "done"; s.icuId = r.target; s.icuRecId = r.id; errors.remove("icu") }
                    .onFailure { e -> s.icuState = outcome(e); errors["icu"] = ErrText.shown("GymLogActivity", e) }
                GymLogStore.save(app, s); runOnUiThread { showDone() }
            }
            val end = s.endMs ?: System.currentTimeMillis()
            GymLogStore.putDone(app, GymLogStore.Done(GymLogStore.dateOf(s.startMs), s.startMs, ((end - s.startMs) / 1000).toInt(), s.routineId, s.routineTitle, s.icuId, s.hevyId))
            runCatching { Refresh.now(app, replace = false) }
            runOnUiThread { busy = false; showDone() }
            // intervals.icu works the load out from the heart rate within a minute or so
            val aid = s.icuId
            if (aid != null && s.load == null) for (wait in listOf(5, 10, 15, 30, 60)) {
                Thread.sleep(wait * 1000L)
                val l = GymLogSend.loadOf(app, aid) ?: continue
                s.load = l; GymLogStore.save(app, s); runOnUiThread { showDone() }
                break
            }
        }.start()
    }

    // ---------------------------------------------------------------- after Finish

    private fun showDone() {
        val s = st ?: return
        if (isFinishing) return
        finishedScreen = true
        top.removeAllViews(); col.removeAllViews(); bottom.removeAllViews()
        val min = (s.elapsedSec(System.currentTimeMillis()) + 30) / 60
        val load = when {
            s.fromRun -> null
            s.load != null -> "load ${s.load}"
            s.icuState == "done" -> "load … (intervals.icu is working it out)"
            else -> null
        }
        ui.header(top, listOfNotNull("Gym done", GymLogCalc.titleFromEventName(s.routineTitle), "$min min", load).joinToString(" · "), "${s.doneSets} sets")
        val c = ui.card(col)
        fun line(t: String, color: Int) = ui.text(c, t, 14f, color, top = 8)
        fun undoLink(text: String, recId: String?, then: () -> Unit) {
            val rec = recId?.let { id -> FixLog.all(this).firstOrNull { it.id == id } } ?: return
            if (!rec.undoable) return
            ui.text(c, text, 13.5f, GymColors.LINK, bold = true, top = 2).setOnClickListener {
                val app = applicationContext
                Thread {
                    val r = runCatching { IcuWriteLock.hold { FixLog.undo(app, rec) } }
                    runOnUiThread {
                        r.onSuccess { then(); GymLogStore.save(app, s); Toast.makeText(this, "Put back", Toast.LENGTH_LONG).show() }
                            .onFailure { e -> Toast.makeText(this, "Undo failed: ${ErrText.shown("GymLogActivity", e)}", Toast.LENGTH_LONG).show() }
                        showDone()
                    }
                }.start()
            }
        }
        fun retry(text: String, f: () -> Unit) { ui.text(c, text, 13.5f, GymColors.LINK, bold = true, top = 2).setOnClickListener { f() } }
        // Hevy workout
        when (s.hevyState) {
            "done" -> line("✓ Logged in Hevy exactly as done", GymColors.GOOD)
            "pending" -> line("Sending the workout to Hevy…", GymColors.DIM)
            "unknown" -> { line("Hevy: not sure it arrived (${errors["hevy"] ?: "the connection dropped"}). Check Hevy before sending again.", GymColors.WARN); retry("Send to Hevy again") { send(s, null) } }
            "failed" -> { line("Not sent to Hevy: ${errors["hevy"] ?: "it refused"}", GymColors.BAD); retry("Try again") { send(s, null) } }
            else -> line("Hevy: waiting", GymColors.DIM)
        }
        // intervals.icu
        when (s.icuState) {
            "done" -> {
                line("✓ Uploaded to intervals.icu with ${s.hr.count { it > 0 }} s of heart rate" + if (s.eventId != null) " · paired with the plan" else "", GymColors.GOOD)
                undoLink("Undo: remove it from intervals.icu", s.icuRecId) { s.icuState = "undone" }
            }
            "pending" -> line("Uploading the heart rate to intervals.icu…", GymColors.DIM)
            "skip" -> line("intervals.icu: part of your run, so no separate activity (the run has the heart rate)", GymColors.DIM)
            "undone" -> line("Removed from intervals.icu", GymColors.DIM)
            "unknown" -> { line("intervals.icu: not sure the upload arrived (${errors["icu"] ?: "the connection dropped"})", GymColors.WARN); retry("Check and upload again") { send(s, null) } }
            "failed" -> { line("Not uploaded to intervals.icu: ${errors["icu"] ?: "it refused"}", GymColors.BAD); retry("Try again") { send(s, null) } }
            else -> line("intervals.icu: waiting", GymColors.DIM)
        }
        // routine
        when (s.routineState) {
            "done" -> { line("✓ Saved the changes to ${s.routineTitle} in Hevy", GymColors.GOOD); undoLink("Undo: put ${s.routineTitle} back as it was", s.routineRecId) { s.routineState = "undone" } }
            "pending" -> line("Saving the changes to ${s.routineTitle}…", GymColors.DIM)
            "asking" -> line("Routine: choose which changes to keep", GymColors.DIM)
            "skip" -> line("${s.routineTitle} kept as it was", GymColors.DIM)
            "undone" -> line("${s.routineTitle} put back as it was", GymColors.DIM)
            "failed" -> {
                line("Routine not changed: ${errors["routine"] ?: "Hevy refused"}", GymColors.BAD)
                retry("Review the changes again") { changesSheet(s, GymLogCalc.changes(s), onlyRoutine = true) }
            }
            else -> line("Routine: waiting", GymColors.DIM)
        }
        val settled = s.hevyState in setOf("done", "skip") && s.icuState in setOf("done", "skip", "undone") && s.routineState in setOf("done", "skip", "undone", "failed")
        ui.button(col, if (settled) "Close" else "Close (unsent parts wait here)", primary = settled) {
            if (settled && (s.load != null || s.icuState != "done")) { GymLogLive.st = null; GymLogStore.clear(this) }
            finish()
        }
        if (busy || sheetShowing) return
        // a finished workout opened again whose parts never started (killed right after Finish): carry on
        if (s.hevyState == "" || s.icuState == "" || s.routineState == "") {
            if (s.routineState == "") {
                val ch = if (s.routineId != null) GymLogCalc.changes(s) else emptyList()
                if (ch.any { it.tickable }) { changesSheetLater(s, ch); return } else s.routineState = "skip"
            }
            send(s, null)
        } else if (s.icuState == "done" && s.load == null && s.icuId != null) pollLoadOnce(s)
    }

    private var sheetQueued = false
    private fun changesSheetLater(s: LState, ch: List<GymLogCalc.Change>) {
        if (sheetQueued) return
        sheetQueued = true
        col.post { sheetQueued = false; if (!isFinishing) changesSheet(s, ch, onlyRoutine = false) }
    }

    private var polled = false
    private fun pollLoadOnce(s: LState) {
        if (polled) return
        polled = true
        val app = applicationContext; val id = s.icuId ?: return
        Thread {
            val l = GymLogSend.loadOf(app, id)
            if (l != null) { s.load = l; GymLogStore.save(app, s); runOnUiThread { showDone() } }
        }.start()
    }
}
