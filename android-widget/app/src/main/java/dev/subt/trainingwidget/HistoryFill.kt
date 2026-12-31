package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.time.LocalDate
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * One-time fill of the training load on past activities that have none (load 0 or missing), so the Fitness curve does not
 * drop those days. Pure rule in [loadFor]; [scan] reads the whole history from intervals.icu a year at a time, [run] writes
 * only icu_training_load (every change logged with its previous value, see [FixLog]).
 */
object HistoryFill {
    enum class Cat(val label: String) { STRENGTH("Gym / strength"), YOGA("Yoga / Pilates"), SWIM("Swim") }

    private val NEVER = Regex("run|ride|bike|biking|cycl|walk|hike", RegexOption.IGNORE_CASE)
    private val STRENGTH_TYPES = setOf("weighttraining", "workout", "crossfit", "hiit", "elliptical", "stairstepper", "rowing", "other", "")
    private val GYM_NAME = Regex("\\b(gym|strength|weights?|iso\\w*|hevy)", RegexOption.IGNORE_CASE)

    /** Which kind of session this is, or null when the app never fills it (runs, bikes, walks, hikes, anything else). */
    fun classify(type: String, name: String): Cat? {
        val t = type.trim()
        if (NEVER.containsMatchIn(t)) return null
        val tl = t.lowercase()
        return when {
            tl.contains("yoga") || tl.contains("pilates") -> Cat.YOGA
            tl.contains("swim") -> Cat.SWIM
            tl in STRENGTH_TYPES -> Cat.STRENGTH
            GYM_NAME.containsMatchIn(name) -> Cat.STRENGTH
            else -> null
        }
    }

    /** Load by year for strength: 2024 and later 5, 2021–2023 20, before 2021 15. */
    fun strengthLoad(year: Int) = if (year >= 2024) 5 else if (year >= 2021) 20 else 15

    /** The load to write for an activity, or null when it should be left alone (it has a load, or it is not a kind we fill). */
    fun loadFor(type: String, name: String, date: LocalDate, load: Int?): Int? {
        if (load != null && load > 0) return null
        return when (classify(type, name)) {
            Cat.STRENGTH -> strengthLoad(date.year)
            Cat.YOGA -> 6
            Cat.SWIM -> 5
            null -> null
        }
    }

    data class Cand(val row: IcuApi.ActRow, val newLoad: Int) {
        val year get() = row.date.take(4)
    }

    class Plan(val cands: List<Cand>, val failedYears: List<Int> = emptyList(), val retract: List<FixLog.Rec> = emptyList()) {
        val count get() = cands.size
        /** Year → (activity type → count), the numbers the confirm dialog lists. */
        fun counts(): Map<String, Map<String, Int>> = cands.groupBy { it.year }.toSortedMap()
            .mapValues { (_, l) -> l.groupBy { it.row.type.ifBlank { "no type" } }.mapValues { it.value.size } }

        /** "2023: Yoga ×3 → 6, WeightTraining ×18 → 20" per line. */
        fun lines(): List<String> = cands.groupBy { it.year }.toSortedMap().map { (y, l) ->
            y + ": " + l.groupBy { it.row.type.ifBlank { "no type" } }.entries.sortedBy { it.key }.joinToString(", ") { (t, c) ->
                "$t ×${c.size} → ${c.map { it.newLoad }.distinct().joinToString("/")}"
            }
        }
    }

    /** The candidates among [rows] (activities already undone by the user, and duplicates, are skipped). */
    fun plan(rows: List<IcuApi.ActRow>, skip: Set<String> = emptySet()): List<Cand> = rows.mapNotNull { r ->
        if (r.id in skip) return@mapNotNull null
        val d = runCatching { LocalDate.parse(r.date) }.getOrNull() ?: return@mapNotNull null
        if (isDuplicate(r, rows)) return@mapNotNull null
        loadFor(r.type, r.name, d, r.load)?.let { Cand(r, it) }
    }.distinctBy { it.row.id }

    private fun startOf(r: IcuApi.ActRow) = r.start?.let { runCatching { java.time.LocalDateTime.parse(it.take(19)) }.getOrNull() }

    /**
     * A no-load entry that copies a session already loaded elsewhere: same day, another activity that isn't a run / ride / walk /
     * hike has a load and starts within 3 hours (a Garmin "Strength" session with its MyFitnessPal or Hevy copy, a Multisport part).
     */
    fun isDuplicate(r: IcuApi.ActRow, rows: List<IcuApi.ActRow>): Boolean {
        val t = startOf(r)
        return rows.any { o ->
            o.id != r.id && o.date == r.date && (o.load ?: 0) > 0 && !NEVER.containsMatchIn(o.type) &&
                (t == null || startOf(o)?.let { Math.abs(java.time.Duration.between(t, it).toMinutes()) <= 180 } ?: true)
        }
    }

    /** Loads this app filled earlier on activities that now turn out to be duplicates: these get put back. */
    fun retractions(ctx: Context, rows: List<IcuApi.ActRow>): List<FixLog.Rec> {
        val filled = FixLog.all(ctx).filter { it.why == FixLog.Why.LOAD_FILL && it.undoable }.associateBy { it.target }
        if (filled.isEmpty()) return emptyList()
        return rows.filter { it.id in filled && isDuplicate(it, rows) }.mapNotNull { filled[it.id] }
    }

    const val FIRST_YEAR = 2010

    /** Reads every activity from 2010 to today, one year per request, and returns what would be filled. Read-only. */
    fun scan(creds: Credentials, ctx: Context, today: LocalDate = LocalDate.now()): Plan {
        val api = IcuApi(creds)
        val skip = FixLog.undoneTargets(ctx)
        val cands = ArrayList<Cand>(); val failed = ArrayList<Int>(); val retract = ArrayList<FixLog.Rec>()
        for (y in FIRST_YEAR..today.year) {
            val from = LocalDate.of(y, 1, 1); val to = minOf(LocalDate.of(y, 12, 31), today)
            try {
                val rows = runCatching { api.fetchActivityRows(from, to.plusDays(1)) }.recoverCatching { if (it is AuthException) throw it else api.fetchActivityRows(from, to.plusDays(1)) }.getOrThrow()
                cands += plan(rows.filter { it.date.take(4) == y.toString() }, skip)
                retract += retractions(ctx, rows)
            } catch (e: AuthException) { throw e } catch (e: Exception) { failed += y; DebugLog.error("history fill: year $y not read", e) }
        }
        DebugLog.decision(ctx, "history fill scan: ${cands.size} candidates, ${retract.size} retractions, ${skip.size} undone ids skipped, failed years $failed")
        return Plan(cands, failed, retract.distinctBy { it.id })
    }

    /** [left]: not tried because intervals.icu kept answering 429 (the run stops and keeps what was written). */
    class Result(val done: Int, val failed: Int, val left: Int = 0, val stoppedBy: String? = null)

    /** Writes the loads (3 at a time), logging in batches of 100 under one bulk id. [onProgress] gets (done, total) from worker threads. */
    fun run(ctx: Context, plan: Plan, onProgress: (Int, Int) -> Unit = { _, _ -> }): Result = IcuWriteLock.hold { runLocked(ctx, plan, onProgress) }

    private fun runLocked(ctx: Context, plan: Plan, onProgress: (Int, Int) -> Unit): Result {
        val creds = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        PreviewAsk.agree()   // part of the fill you started or that runs by itself: no question per record
        for (r in plan.retract) runCatching { FixLog.undo(ctx, r) }
        val api = GymIcu(creds)
        val batch = FixLog.newId()
        val queue = ConcurrentLinkedQueue<FixLog.Rec>()
        val ok = AtomicInteger(); val bad = AtomicInteger(); val left = AtomicInteger()
        val halted = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val lock = Any()
        fun flush() = synchronized(lock) { val l = ArrayList<FixLog.Rec>(); while (true) l += (queue.poll() ?: break); FixLog.addAll(ctx, l) }
        val pool = Executors.newFixedThreadPool(3)
        try {
            for (c in plan.cands) pool.execute {
                if (halted.get() != null) { left.incrementAndGet(); return@execute }
                try {
                    val before = JSONObject().put("icu_training_load", c.row.load ?: JSONObject.NULL)
                    queue.add(FixWrite.activity(ctx, api, c.row.id, c.row.date, FixLog.Why.LOAD_FILL, c.row.name.ifBlank { c.row.type.ifBlank { "Activity" } },
                        JSONObject().put("icu_training_load", c.newLoad), batch = batch, knownBefore = before, log = false))
                    ok.incrementAndGet()
                } catch (e: RateLimitException) { halted.compareAndSet(null, Pacing.reason(e)); left.incrementAndGet() }
                catch (e: Exception) { bad.incrementAndGet() }
                val n = ok.get() + bad.get()
                if (n % 100 == 0) flush()
                onProgress(n, plan.count)
            }
        } finally {
            pool.shutdown()
            pool.awaitTermination(2, TimeUnit.HOURS)
            flush()
        }
        return Result(ok.get(), bad.get(), left.get(), halted.get())
    }
}

/** The confirm dialog and the run, shared by the Gym page (once) and Settings → Gym (again, any time). */
object HistoryFillUi {
    @Volatile private var busy = false
    const val FLAG_ASKED = "history_fill_asked"

    /** Gym page: scans once (until the dialog has been shown), then asks. Does nothing when there is nothing to fill or it was already asked. */
    fun askOnce(a: Activity, onFinished: () -> Unit = {}) {
        if (Prefs.credentials(a) == null || GymStore.flag(a, FLAG_ASKED)) return
        scanAndAsk(a, manual = false, onFinished)
    }

    /** Settings → Gym: always scans and shows the result, even "nothing to fill". */
    fun again(a: Activity, say: (String) -> Unit = {}, onFinished: () -> Unit = {}) = scanAndAsk(a, manual = true, onFinished, say)

    private fun scanAndAsk(a: Activity, manual: Boolean, onFinished: () -> Unit, say: (String) -> Unit = {}) {
        val creds = Prefs.credentials(a) ?: run { say("Connect intervals.icu first."); return }
        if (busy) { say("Already running."); return }
        busy = true
        if (manual) say("Looking through your history year by year…")
        val app = a.applicationContext
        Thread {
            val r = runCatching { HistoryFill.scan(creds, app) }
            a.runOnUiThread {
                busy = false
                if (a.isFinishing) return@runOnUiThread
                r.onFailure { say("Couldn't read the history: ${ErrText.shown("HistoryFill", it)}") }
                r.onSuccess { plan ->
                    if (plan.count == 0 && plan.retract.isEmpty()) {
                        say(if (plan.failedYears.isEmpty()) "Nothing to fill: every activity of those kinds already has a load." else "Nothing found; couldn't read ${plan.failedYears.joinToString()}.")
                        if (!manual && plan.failedYears.isEmpty()) GymStore.setFlag(a, FLAG_ASKED)
                    } else confirm(a, plan, onFinished, say)
                }
            }
        }.start()
    }

    private fun confirm(a: Activity, plan: HistoryFill.Plan, onFinished: () -> Unit, say: (String) -> Unit) {
        GymStore.setFlag(a, FLAG_ASKED)
        val msg = "Only activities whose load is 0 or missing. Runs, rides, walks and hikes are never touched. Only the training load is written " +
            "(gym 5 from 2024, 20 for 2021–2023, 15 before; yoga / Pilates 6; swim 5). Every change is listed under Fixed by Training Today with its old value, so it can be undone.\n\n" +
            plan.lines().joinToString("\n") + (if (plan.retract.isNotEmpty()) "\n\nAlso puts back ${plan.retract.size} load(s) filled earlier on duplicates of sessions Garmin already loaded." else "") +
            "\n\nSkipped: entries that copy a session already loaded that day (MyFitnessPal / Hevy copies, Multisport parts)." + (if (plan.failedYears.isNotEmpty()) "\n\nCouldn't read: ${plan.failedYears.joinToString()}" else "")
        AlertDialog.Builder(a).setTitle("Fill missing loads on ${plan.count} past activities?").setMessage(msg)
            .setPositiveButton("Fill ${plan.count}") { _, _ -> start(a, plan, onFinished, say) }
            .setNegativeButton("Not now", null).show()
    }

    private fun start(a: Activity, plan: HistoryFill.Plan, onFinished: () -> Unit, say: (String) -> Unit) {
        if (busy) return
        busy = true
        val app = a.applicationContext
        val prog = TextView(a).apply { text = "Writing 0 of ${plan.count}…"; setPadding(48, 32, 48, 8); textSize = 15f }
        val dlg = AlertDialog.Builder(a).setTitle("Filling loads").setView(prog).setCancelable(false).show()
        Thread {
            IcuHttp.onWait = { _, ms -> a.runOnUiThread { if (dlg.isShowing) prog.text = "intervals.icu asked us to slow down: waiting ${(ms + 999) / 1000} s, then carrying on…" } }
            val r = runCatching { HistoryFill.run(app, plan) { n, t -> a.runOnUiThread { if (dlg.isShowing) prog.text = "Writing $n of $t…" } } }
            IcuHttp.onWait = null
            a.runOnUiThread {
                busy = false
                runCatching { dlg.dismiss() }
                val msg = r.fold({ "✓ Filled ${it.done} activities" + (if (it.failed > 0) ", ${it.failed} failed (run it again from Settings → Gym)" else "") +
                    (if (it.stoppedBy != null) ". Stopped: ${it.stoppedBy}. ${it.left} not tried yet; run it again from Settings → Gym to do the rest" else "") + ". See Fixed by Training Today. The Years page updates in a minute." },
                    { "Couldn't fill: ${ErrText.shown("HistoryFill", it)}" })
                say(msg)
                if (!a.isFinishing) Toast.makeText(a, msg, Toast.LENGTH_LONG).show()
                GymSync.refreshAsync(app) { runCatching { a.runOnUiThread { onFinished() } } }
                onFinished()
            }
            // intervals.icu recalculates Fitness after load changes: re-read the wellness history a minute later
            if (r.isSuccess && (r.getOrNull()?.done ?: 0) > 0) YearsData.refreshLater(app, 60)
        }.start()
    }
}
