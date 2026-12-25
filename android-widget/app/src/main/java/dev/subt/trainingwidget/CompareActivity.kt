package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * Two sessions next to each other: both curves on one chart (reps lined up at each rep's start, long and easy runs by time from the start),
 * the work steps' averages, and rep by rep. Opened from a workout ("Compare ›") or from the SubT analysis card with the pair chosen. Reads
 * only; curves are fetched when the screen opens and kept in the workout page's cache.
 */
class CompareActivity : Activity() {
    companion object {
        const val EXTRA_ID = "activity_id"
        const val EXTRA_OTHER = "other_id"
        private const val EXTRA_FROM_WORKOUT = "from_workout"
        /** Lines in the list before "Show more ›". */
        private const val SHORT_LIST = 8

        /** [other] null: the most recent earlier session with the same reps (or length) is picked. */
        fun open(ctx: Context, id: String, other: String? = null) = ctx.startActivity(Intent(ctx, CompareActivity::class.java)
            .putExtra(EXTRA_ID, id).putExtra(EXTRA_OTHER, other).putExtra(EXTRA_FROM_WORKOUT, ctx is WorkoutActivity))
    }

    private lateinit var ui: GymUi
    private lateinit var col: LinearLayout
    private var id = ""
    private var otherId: String? = null
    private var fromWorkout = false

    private var now: CompareData.Loaded? = null
    private var then: CompareData.Loaded? = null
    private var nowMsg: String? = null
    private var thenMsg: String? = null
    private var listMsg: String? = null
    private var cands: List<Compare.Cand> = emptyList()

    private var picking = false
    private var more = false
    private var anyRun = false
    private var metric = CompareData.Metric.HR

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        id = intent?.getStringExtra(EXTRA_ID).orEmpty()
        otherId = intent?.getStringExtra(EXTRA_OTHER)?.takeIf { it.isNotEmpty() && it != id }
        fromWorkout = intent?.getBooleanExtra(EXTRA_FROM_WORKOUT, false) == true
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col); setContentView(sv)
        loadNow()
        otherId?.let { loadThen(it) }
    }

    // ---------------------------------------------------------------- loading

    private fun loadNow() {
        nowMsg = "Loading from intervals.icu…"; render()
        val app = applicationContext; val want = id
        Thread {
            val r = runCatching { CompareData.load(app, want) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                r.onSuccess { now = it; nowMsg = null; loadList(it) }.onFailure { nowMsg = "Couldn't load: ${ErrText.shown("CompareActivity", it)}" }
                render()
            }
        }.start()
    }

    private fun loadThen(other: String) {
        otherId = other; intent?.putExtra(EXTRA_OTHER, other)
        then = null; thenMsg = "Loading the other session…"; render()
        val app = applicationContext
        Thread {
            val r = runCatching { CompareData.load(app, other) }
            runOnUiThread {
                if (isFinishing || isDestroyed || otherId != other) return@runOnUiThread
                r.onSuccess { then = it; thenMsg = null }.onFailure { thenMsg = "Couldn't load: ${ErrText.shown("CompareActivity", it)}" }
                render()
            }
        }.start()
    }

    /** The sessions to pick from: the phone's list first, then intervals.icu's when that is old. */
    private fun loadList(l: CompareData.Loaded) {
        listMsg = "Loading your sessions…"
        val app = applicationContext
        Thread {
            // the reps really done, for the SubT sessions the app has read already
            val known = Compare.sessions(Prefs.subtReps(app)?.second.orEmpty()).filter { it.date.take(7) >= SubtWorkouts.SWITCH_MONTH }.associate { s -> s.id to s.reps.map { it.seconds } }
            fun of(li: CompareData.Listing?) = li?.acts.orEmpty().mapNotNull { Compare.cand(it, known[it.id]) }
            val old = CompareData.listing(app)
            val fresh = !CompareData.stale(old, listOf(l.id))
            val first = of(old)
            runOnUiThread { if (!isFinishing && !isDestroyed && first.isNotEmpty()) { cands = first; if (fresh) listMsg = null; choose(last = fresh) } }
            if (fresh) return@Thread
            val r = runCatching { CompareData.refresh(app, Prefs.credentials(app) ?: throw IllegalStateException("Connect intervals.icu in Settings."), l.act) }
            val got = r.getOrNull()?.let { of(it) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (got != null) { cands = got; listMsg = null } else listMsg = "Couldn't load your sessions: ${ErrText.shown("CompareActivity", r.exceptionOrNull() ?: IllegalStateException())}"
                choose(last = true)
            }
        }.start()
    }

    /** Picks the most recent earlier session with the same reps when none is chosen; with none like it (and nothing more to [last]-load) the list opens. */
    private fun choose(last: Boolean) {
        val c = now?.cand
        if (otherId == null && c != null) {
            // an old list may miss a newer session, so the pick waits for the fresh one
            val pick = if (last) Compare.lastSame(c, cands) else null
            if (pick != null) { loadThen(pick.act.id); return }
            if (last) picking = true
        }
        render()
    }

    // ---------------------------------------------------------------- screen

    private fun openWorkout(l: CompareData.Loaded) {
        if (fromWorkout && l.id == id) finish() else WorkoutActivity.open(this, l.id, l.det.name)
    }

    private fun render() {
        Scrubber.clearSticky()
        col.removeAllViews()
        ui.header(col, "Compare", "", debug = {
            "compare" to listOf("this: $id", "other: ${otherId ?: "none"}", "reps: ${now?.reps?.size ?: 0} / ${then?.reps?.size ?: 0}", "list: ${cands.size} · ${listMsg ?: "ok"}")
        })
        val a = now
        if (a == null) {
            val c = ui.card(col)
            ui.text(c, nowMsg ?: "Loading…", 14f, GymColors.DIM)
            if (nowMsg?.startsWith("Couldn't") == true) ui.button(c, "Try again") { loadNow() }
            return
        }
        if (a.cand == null) { ui.text(ui.card(col), "Only runs and rides can be compared.", 14f, GymColors.DIM); return }
        val b = then
        pairCard(a, b)
        if (b == null) {
            val msg = thenMsg ?: return
            val c = ui.card(col)
            ui.text(c, msg, 14f, GymColors.DIM)
            otherId?.let { o -> if (msg.startsWith("Couldn't")) ui.button(c, "Try again") { loadThen(o) } }
            return
        }
        if (a.ride != b.ride) { ui.text(ui.card(col), "A run and a ride can't be compared.", 14f, GymColors.DIM); return }
        val dayA = Compare.dayText(a.act.date, b.act.date); val dayB = Compare.dayText(b.act.date, a.act.date)
        chartCard(a, b, dayA, dayB)
        tables(a, b, dayA, dayB)
        val care = ui.card(col)
        ui.text(care, "Read it with care", 15f, bold = true)
        ui.text(care, "Heat, sleep and hills change heart rate too, so the temperature and climb are always shown.", 13f, GymColors.DIM, top = 4)
    }

    /** The two sessions in their curve colours, and the list to change the other one. */
    private fun pairCard(a: CompareData.Loaded, b: CompareData.Loaded?) {
        val c = ui.card(col)
        val other = b?.act ?: otherId?.let { o -> cands.firstOrNull { it.act.id == o }?.act }
        ui.text(c, "${a.det.name} · ${Compare.dayText(a.act.date, other?.date)}", 15f, CompareUi.NOW, bold = true)
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(6), 0, 0) }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ui.text(left, other?.let { "${it.name} · ${Compare.dayText(it.date, a.act.date)}" } ?: "Pick the other session", 15f, if (other != null) CompareUi.THEN else GymColors.DIM, bold = other != null)
        r.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val flip = { picking = !picking; render() }
        val link = LinearLayout(this).apply { setPadding(ui.dp(10), 0, 0, 0); setOnClickListener { flip() } }
        ui.text(link, if (picking) "Close" else if (other != null) "Change ›" else "Pick ›", 14f, GymColors.LINK)
        r.addView(link)
        c.addView(r)
        if (b != null) Compare.tempNote(Compare.tempPair(a.temps, b.temps))?.let { ui.text(c, it, 12.5f, GymColors.DIM, top = 6) }
        if (picking) picker(c, a)
    }

    private fun picker(c: LinearLayout, a: CompareData.Loaded) {
        val me = a.cand ?: return
        ui.text(c, "Pick the other session", 15f, bold = true, top = 12)
        ui.text(c, if (anyRun) "All your ${if (a.ride) "rides" else "runs"}, newest on top" else "Same kind of session first, newest on top", 12.5f, GymColors.DIM, top = 2)
        listMsg?.let { ui.text(c, it, 12.5f, GymColors.FAINT, top = 4) }
        fun day(d: String) = Compare.dayText(d, a.act.date)
        CompareUi.pickRow(this, c, a.det.name, day(a.act.date), "this one", CompareUi.NOW, null)
        val all = Compare.choices(me, cands)
        val list = if (anyRun) all.sortedByDescending { it.first.act.start } else all.filter { it.second < 2 }
        if (list.isEmpty() && listMsg == null) ui.text(c, "No other session of this kind yet", 13f, GymColors.DIM, top = 4)
        for ((x, _) in if (more) list else list.take(SHORT_LIST)) {
            val on = x.act.id == otherId
            CompareUi.pickRow(this, c, x.act.name, day(x.act.date), (x.act.weatherC ?: x.act.watchC)?.let { Fmt.temp(it) } ?: "–", if (on) CompareUi.THEN else null) {
                picking = false; more = false; anyRun = false
                if (on) render() else loadThen(x.act.id)
            }
        }
        if (!more && list.size > SHORT_LIST) ui.text(c, "Show more ›", 13f, GymColors.LINK, top = 6).setOnClickListener { more = true; render() }
        if (!anyRun && all.any { it.second == 2 }) ui.text(c, "Any run ›", 13f, GymColors.LINK, top = 10).setOnClickListener { anyRun = true; more = false; render() }
    }

    private fun chartCard(a: CompareData.Loaded, b: CompareData.Loaded, dayA: String, dayB: String) {
        val c = ui.card(col)
        val ride = a.ride
        val s = CompareUi.spec(a, b, metric, dayA, dayB)
        fun name(m: CompareData.Metric) = if (m == CompareData.Metric.PACE && ride) "Speed" else m.label
        ui.text(c, "${name(metric)} over the ${if (s.slots.isNotEmpty()) "reps" else if (ride) "ride" else "run"}", 15f, bold = true)
        CompareUi.cells(this, c, listOf(dayA to CompareUi.NOW, dayB to CompareUi.THEN, (if (s.slots.isNotEmpty()) "lined up at each rep" else "lined up at the start") to GymColors.FAINT),
            listOf(0.8f, 0.8f, 1.6f), 12.5f, 3, setOf(0, 1))
        if (s.now.isEmpty() && s.then.isEmpty()) ui.text(c, "No ${name(metric).lowercase()} recorded in these two.", 13f, GymColors.DIM, top = 8)
        else {
            val v = CompareUi.Chart(this, s) { first -> openWorkout(if (first) a else b) }
            c.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(210)).apply { topMargin = ui.dp(4) })
            val missing = if (s.now.isEmpty()) dayA else if (s.then.isEmpty()) dayB else null
            if (missing != null) ui.text(c, "No ${name(metric).lowercase()} recorded on $missing.", 12.5f, GymColors.DIM, top = 4)
        }
        // under the graph, so the scrub label (drawn above it) never covers them
        ui.chipRow(c, CompareData.Metric.entries.map { m -> ui.chip(name(m), m == metric) { metric = m; render() } })
    }

    private fun tables(a: CompareData.Loaded, b: CompareData.Loaded, dayA: String, dayB: String) {
        val temps = Compare.tempPair(a.temps, b.temps)
        val ra = a.reps; val rb = b.reps
        if (ra != null && rb != null) {
            var sa = Compare.stepsSide(ra, a.ride); var sb = Compare.stepsSide(rb, b.ride)
            // no climb per step on one of them: the whole workout's climb for both
            val whole = sa.climb == null || sb.climb == null
            if (whole) { sa = sa.copy(climb = a.det.elevGain); sb = sb.copy(climb = b.det.elevGain) }
            CompareUi.table(this, ui.card(col), "Work steps", dayA, dayB, Compare.table(sa, sb, temps, a.ride, if (whole) "Climb, all" else "Climb"))
            val c = ui.card(col)
            CompareUi.table(this, c, "Each rep", dayA, dayB, Compare.repRows(Compare.repVals(ra), Compare.repVals(rb)), "HR", listOf(0.8f, 1.3f, 1.3f, 0.6f))
        } else {
            CompareUi.table(this, ui.card(col), if (a.ride) "Whole ride" else "Whole run", dayA, dayB, Compare.table(Compare.wholeSide(a.det), Compare.wholeSide(b.det), temps, a.ride))
            val h = Compare.halvesTable(a.halves, b.halves, a.ride)
            if (h.isNotEmpty()) {
                val c = ui.card(col)
                CompareUi.table(this, c, "Each half", dayA, dayB, h, weights = listOf(1.5f, 1.05f, 1.05f, 0.7f))
                ui.text(c, if (a.ride) "Halves by time." else "Halves by time, without stops.", 12f, GymColors.FAINT, top = 6)
            }
        }
    }
}
