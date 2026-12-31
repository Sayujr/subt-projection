package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import org.json.JSONObject
import java.net.URLEncoder
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * The three actions of the session details sheet: switch a gym session between Isometric and Compound, add a double, shorten a run.
 * Each is asked first (with what will change), written to intervals.icu one request at a time under [IcuWriteLock], recorded in the
 * change log ([FixLog], so it shows in the Plan tab's "Changes to intervals.icu" with Undo) and offers Undo right after. The event is
 * read and saved before any PUT, so Undo puts back exactly what was there. The rules are in [SessionRules].
 */
object SessionFlow {
    private fun dateOf(w: Workout): LocalDate? = runCatching { LocalDate.parse(w.date) }.getOrNull()
    private fun isRun(w: Workout) = w.type.contains("Run", ignoreCase = true)
    private fun upcoming(w: Workout) = w.eventId != null && w.status == WorkoutStatus.PLANNED && w.activityId == null &&
        dateOf(w)?.let { !it.isBefore(LocalDate.now()) } == true

    // ---------------------------------------------------------------- what the sheet offers

    /** For a planned gym session this app named: true = can switch to Compound, false = can switch to Isometric; null = not offered. */
    fun gymSwitchToCompound(w: Workout): Boolean? = when {
        !upcoming(w) || isRun(w) -> null
        Gym.isIsoEventName(w.name) -> true
        Gym.liftOfEventName(w.name) != null -> false
        else -> null
    }

    /** Shorten: a planned run (not a race, a time trial or a test, which have to stay as written). */
    fun canShorten(w: Workout): Boolean = upcoming(w) && isRun(w) && SwapFlow.kindOf(w).let { it != Swaps.Kind.TT && it != Swaps.Kind.RACE && it != Swaps.Kind.OTHER }

    /** Add a double: see [SessionRules.canDouble]; the day's runs come from the week the app already has. */
    fun canDouble(ctx: Context, w: Workout): Boolean {
        if (!upcoming(w) || !isRun(w)) return false
        val d = dateOf(w) ?: return false
        val runs = RunWindows.weekRuns(ctx).filter { it.date == w.date && isRun(it) }.let { l -> if (l.any { it.eventId == w.eventId }) l else l + w }
        val now = LocalTime.now()
        if (Doubles.blocked(ctx, d) != null) return false
        return SessionRules.canDouble(d, LocalDate.now(), now.hour * 60 + now.minute, runs.map { SwapFlow.kindOf(it) })
    }

    // ---------------------------------------------------------------- shared bits

    private fun creds(ctx: Context) = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")

    private fun getEvent(c: Credentials, id: Long): JSONObject =
        JSONObject(IcuHttp.request(c, "GET", "/athlete/${URLEncoder.encode(c.athleteId, "UTF-8")}/events/$id"))

    private fun loadOf(ev: JSONObject): Int? = if (ev.has("icu_training_load") && !ev.isNull("icu_training_load")) ev.optDouble("icu_training_load").let { Math.round(it).toInt() } else null

    internal fun gone(a: Activity) = a.isFinishing || a.isDestroyed

    internal fun fail(a: Activity, e: Throwable) {
        a.runOnUiThread {
            if (!gone(a)) AlertDialog.Builder(a).setMessage("Couldn't do it: ${ErrText.shown("SessionFlow", e)}").setPositiveButton("OK", null).show()
        }
    }

    private fun info(a: Activity, msg: String) {
        a.runOnUiThread { if (!gone(a)) AlertDialog.Builder(a).setMessage(msg).setPositiveButton("OK", null).show() }
    }

    /** Right after a change: what happened, with Undo (runs on a background thread and returns the message to show). */
    internal fun done(a: Activity, msg: String, undo: () -> String, onChange: () -> Unit) {
        val app = a.applicationContext
        a.runOnUiThread {
            Refresh.now(app, replace = true)
            if (gone(a)) return@runOnUiThread
            AlertDialog.Builder(a).setMessage(msg).setPositiveButton("OK", null)
                .setNeutralButton("Undo") { _, _ ->
                    Thread {
                        val r = runCatching { IcuWriteLock.hold(undo) }.getOrElse { "Couldn't undo: ${ErrText.shown("SessionFlow", it)}" }
                        a.runOnUiThread {
                            Refresh.now(app, replace = true)
                            if (gone(a)) return@runOnUiThread
                            android.widget.Toast.makeText(a, r, android.widget.Toast.LENGTH_LONG).show(); onChange()
                        }
                    }.start()
                }.show()
            onChange()
        }
    }

    // ---------------------------------------------------------------- 1. gym: Isometric <-> Compound

    /** The lift for a new compound day: the one furthest below its share (like the planner), skipping lifts a "hurts" note rules out. */
    internal fun pickLift(b: GymPlan.Built, date: LocalDate, light: Boolean, avoid: Set<Gym.Body>): Gym.Session? {
        val zone = ZoneId.systemDefault()
        val counts = HashMap<Gym.Lift, Int>()
        val seen = HashSet<LocalDate>()
        for (h in b.hevy) {
            val l = h.lift ?: continue
            val d = h.date(zone) ?: continue
            if (!d.isAfter(b.today) && !d.isBefore(b.today.minusDays(180)) && seen.add(d)) counts[l] = (counts[l] ?: 0) + 1
        }
        for (w in b.items) if (GymPlan.isGym(w) && w.status == WorkoutStatus.DONE) {
            val l = Gym.liftOfEventName(w.name) ?: continue
            val d = dateOf(w) ?: continue
            if (!d.isAfter(b.today) && !d.isBefore(b.today.minusDays(180)) && seen.add(d)) counts[l] = (counts[l] ?: 0) + 1
        }
        val n = counts.values.sum() + 1
        val order = Gym.Lift.entries.sortedByDescending { it.share * n - (counts[it] ?: 0) + (3 - it.ordinal) * 1e-6 }
        for (l in order) {
            var s = Gym.compoundSession(date, l, b.byDate).copy(avoid = avoid, light = light)
            for (p in avoid) s = Gym.afterFeel(s, p)
            if (s.kind == Gym.Kind.COMPOUND) return s
        }
        return null
    }

    fun switchGym(a: Activity, w: Workout, onChange: () -> Unit) {
        val toCompound = gymSwitchToCompound(w) ?: return
        val id = w.eventId ?: return
        val date = dateOf(w) ?: return
        val app = a.applicationContext
        Thread {
            try {
                val b = GymPlan.build(app)
                val planned = b.sessions[date]
                val light = planned?.light == true
                val avoid: Set<Gym.Body> = planned?.avoid ?: emptySet()
                val s: Gym.Session = if (toCompound) {
                    pickLift(b, date, light, avoid) ?: throw IllegalStateException("Your note about something hurting rules out every compound lift that day")
                } else {
                    Gym.Session(date, Gym.Kind.ISO, avoid = avoid, light = light)
                }
                val changes = GymFlow.diff(b, mapOf(date to s), setOf(date))
                val ch = changes.singleOrNull() as? GymFlow.Change.Rename
                if (ch == null || ch.eventId != id) throw IllegalStateException("This gym session isn't the one the plan has for that day, so it can't be switched here")
                val warns = SessionRules.gymSwitchWarnings(date, toCompound, b.byDate)
                val target = if (toCompound) "Compound · ${s.lift!!.label}" else "Isometric"
                val oldLoad = b.plannedGym(date)?.plannedLoad ?: 0
                val msg = "“${w.name}” on ${Gym.dayLabel(date)} becomes “${ch.newName}”: the same way the app builds that session (its own workout text), planned load ${if (oldLoad > 0) "$oldLoad → " else ""}${ch.newLoad}.\n\n" +
                    (if (warns.isEmpty()) "" else warns.joinToString("\n") { "⚠ $it" } + "\nIt is allowed; the warning is only a reminder.\n\n") +
                    "Nothing is deleted. Undo puts the name, text and load back as they were."
                val impact = LoadImpactUi.line(app, LoadImpact.add(date, (ch.newLoad - oldLoad).toDouble(), "WeightTraining"))
                a.runOnUiThread {
                    if (gone(a)) return@runOnUiThread
                    AlertDialog.Builder(a).setTitle("Switch to $target?").setMessage(LoadImpactUi.message(msg, impact)).setNegativeButton("Cancel", null)
                        .setPositiveButton("Switch") { _, _ -> applyGym(a, "Switch ${Gym.dayLabel(date)} to ${target.lowercase()}", ch, onChange) }.show()
                }
            } catch (e: Exception) { fail(a, e) }
        }.start()
    }

    private fun applyGym(a: Activity, label: String, ch: GymFlow.Change.Rename, onChange: () -> Unit) {
        val app = a.applicationContext
        Thread {
            try {
                PreviewAsk.check(app)
                val res = IcuWriteLock.hold { GymFlow.apply(app, label, listOf(ch)) }
                runCatching { GymSync.refreshAsync(app) }
                DebugLog.decision(app, "session sheet: gym event ${ch.eventId} '${ch.oldName}' -> '${ch.newName}' on ${ch.date}")
                done(a, "$res\n“${ch.newName}”, planned load ${ch.newLoad}.", {
                    if (GymFlow.lastUndo(app)?.label != label) throw IllegalStateException("A newer gym change is on top; undo it from the Plan tab first")
                    GymFlow.undo(app).also { runCatching { GymSync.refreshAsync(app) } }
                }, onChange)
            } catch (e: Exception) { fail(a, e) }
        }.start()
    }

    // ---------------------------------------------------------------- 2. add a double

    fun addDouble(a: Activity, w: Workout, onChange: () -> Unit) {
        if (!canDouble(a, w)) return
        val date = dateOf(w) ?: return
        val app = a.applicationContext
        Thread {
            try {
                val api = IcuApi(creds(app))
                val minutes = Swaps.doubleMinutes(SwapFlow.slots(app), date)
                val pct = SwapFlow.weekEasyPct(app, api)
                val text = SwapFlow.easyDocText(app, minutes, pct, "Added by Training Today (double for ${w.name}, added by you)")
                val impact = LoadImpactUi.line(app, LoadImpact.add(date, LoadImpact.easyRunLoad(LoadImpactUi.snapshot(app), minutes), "Run", true))
                a.runOnUiThread {
                    if (gone(a)) return@runOnUiThread
                    AlertDialog.Builder(a).setTitle("Add a double?")
                        .setMessage(LoadImpactUi.message("An easy run (double), $minutes min, at ${Swaps.hhmm(SessionRules.DOUBLE_START_MIN)} on ${Gym.dayLabel(date)}.\n\n" +
                            "Length: 60% of this week's median easy run, to 5 min.\nPower: $pct, the same easy range as this week's easy run.\n\nUndo takes it off again.", impact))
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Add") { _, _ -> createDouble(a, w, date, minutes, text, onChange) }.show()
                }
            } catch (e: Exception) { fail(a, e) }
        }.start()
    }

    private fun createDouble(a: Activity, w: Workout, date: LocalDate, minutes: Int, text: String, onChange: () -> Unit) {
        val app = a.applicationContext
        Thread {
            try {
                PreviewAsk.check(app)
                val c = creds(app)
                val api = IcuApi(c)
                val name = "Easy run (double)"
                val rec = IcuWriteLock.hold {
                    // the calendar is read again: a second run may have been added since the sheet opened
                    val runs = api.fetchBuildEvents(date, date).filter { it.optString("type").contains("Run", ignoreCase = true) && it.optString("start_date_local").startsWith(date.toString()) }
                    if (runs.size >= 2) throw IllegalStateException("That day already has two runs")
                    Doubles.check(app, api, date)
                    val id = api.createRunEvent(date.toString(), SessionRules.DOUBLE_START_MIN, name, minutes, text)
                    val r = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), date.toString(), FixLog.Why.PLAN_CHANGE, FixLog.Kind.EVENT_CREATED, id.toString(),
                        "Double on ${Gym.dayLabel(date)}: $name", null, JSONObject().put("name", name))
                    FixLog.add(app, r)
                    r
                }
                val load = runCatching { loadOf(getEvent(c, rec.target.toLong())) }.getOrNull()
                DebugLog.decision(app, "session sheet: double ${rec.target} added on $date ($minutes min, from '${w.name}')")
                done(a, "Added “$name”: $minutes min at ${Swaps.hhmm(SessionRules.DOUBLE_START_MIN)} on ${Gym.dayLabel(date)}" + (load?.let { ", planned load $it" } ?: "") + ".", {
                    FixLog.undo(app, rec)
                    "Undone: the double is off the calendar"
                }, onChange)
            } catch (e: Exception) { fail(a, e) }
        }.start()
    }

    // ---------------------------------------------------------------- 3. shorten

    private val PCTS = listOf(10, 20, 30)

    fun shorten(a: Activity, w: Workout, onChange: () -> Unit) {
        if (!canShorten(w)) return
        val id = w.eventId ?: return
        val app = a.applicationContext
        Thread {
            try {
                val ev = getEvent(creds(app), id)
                val desc = if (ev.isNull("description")) null else ev.optString("description")
                val options = PCTS.mapNotNull { p -> SessionRules.shorten(desc, p)?.let { p to it } }
                a.runOnUiThread {
                    if (gone(a)) return@runOnUiThread
                    if (options.isEmpty()) {
                        AlertDialog.Builder(a).setMessage("This one can't be shortened here: its steps are too short, have too few reps, or aren't a single main step or a repeat set.").setPositiveButton("OK", null).show()
                        return@runOnUiThread
                    }
                    val labels = options.map { (p, s) -> LoadImpactUi.item("−$p% · ${Fmt.durSec(s.oldSeconds)} → ${Fmt.durSec(s.newSeconds)} (${s.note})", shortenImpact(app, w, ev, s)) }.toTypedArray()
                    AlertDialog.Builder(a).setTitle("Shorten “${w.name}”").setItems(labels) { _, i -> confirmShorten(a, w, ev, options[i].first, options[i].second, onChange) }
                        .setNegativeButton("Cancel", null).show()
                }
            } catch (e: Exception) { fail(a, e) }
        }.start()
    }

    /**
     * From the run window's "Short on time" line: the smallest cut (5% steps) that takes off at least [overMin] minutes, offered with the
     * same confirm, load impact and Undo as Shorten. When no cut is that exact (or the text can't be read), the usual Shorten list opens.
     */
    fun shortenToFit(a: Activity, w: Workout, overMin: Int, onChange: () -> Unit) {
        if (!canShorten(w)) return
        val id = w.eventId ?: return
        val app = a.applicationContext
        Thread {
            try {
                val ev = getEvent(creds(app), id)
                val desc = if (ev.isNull("description")) null else ev.optString("description")
                // reps dropped and warm-up / cool-down trimmed first; a proportional shorten only when that can't reach it
                val pick = SessionRules.cutToFit(desc, overMin * 60)?.let { 0 to it }
                    ?: (5..50 step 5).firstNotNullOfOrNull { p -> SessionRules.shorten(desc, p)?.takeIf { it.oldSeconds - it.newSeconds >= overMin * 60 }?.let { p to it } }
                a.runOnUiThread {
                    if (gone(a)) return@runOnUiThread
                    if (pick == null) shorten(a, w, onChange) else confirmShorten(a, w, ev, pick.first, pick.second, onChange, overMin * 60)
                }
            } catch (e: Exception) { fail(a, e) }
        }.start()
    }

    /** Shortening keeps the targets, so the load falls about with the time: the planned load × (new ÷ old time), an estimate. */
    private fun shortenImpact(ctx: Context, w: Workout, ev: JSONObject, s: SessionRules.Shortened): String? {
        val before = (loadOf(ev) ?: w.plannedLoad.takeIf { it > 0 } ?: w.load.takeIf { it > 0 })?.toDouble() ?: return null
        val date = dateOf(w) ?: return null
        if (s.oldSeconds <= 0) return null
        val delta = before * (s.newSeconds.toDouble() / s.oldSeconds - 1.0)
        return LoadImpactUi.line(ctx, LoadImpact.add(date, delta, LoadFactors.typeOf(w), true))
    }

    /** [pct] 0 = the run window's cut to fit ([SessionRules.cutToFit] for [overSec]); otherwise the proportional shorten. */
    private fun confirmShorten(a: Activity, w: Workout, ev: JSONObject, pct: Int, s: SessionRules.Shortened, onChange: () -> Unit, overSec: Int = 0) {
        val before = loadOf(ev) ?: w.plannedLoad.takeIf { it > 0 } ?: w.load.takeIf { it > 0 }
        AlertDialog.Builder(a).setTitle(if (pct == 0) "Cut to fit the window?" else "Shorten by $pct%?")
            .setMessage(LoadImpactUi.message("“${w.name}” on ${Gym.dayLabel(dateOf(w) ?: LocalDate.now())}: ${Fmt.durSec(s.oldSeconds)} → ${Fmt.durSec(s.newSeconds)} (${s.note}).\n\n" +
                "Power targets stay exactly as they are; only the time or the number of reps changes. " +
                "Planned load is ${before?.toString() ?: "not set"} now; intervals.icu works out the new one from the shortened workout and it is shown right after.\n\nUndo puts the original back.", shortenImpact(a, w, ev, s)))
            .setNegativeButton("Cancel", null)
            .setPositiveButton(if (pct == 0) "Cut it" else "Shorten") { _, _ -> applyShorten(a, w, pct, before, onChange, overSec) }.show()
    }

    private fun applyShorten(a: Activity, w: Workout, pct: Int, loadBefore: Int?, onChange: () -> Unit, overSec: Int = 0) {
        val id = w.eventId ?: return
        val app = a.applicationContext
        Thread {
            try {
                PreviewAsk.check(app)
                val c = creds(app)
                val api = IcuApi(c)
                val rec = IcuWriteLock.hold {
                    // read again under the lock: the full event is saved in the record before the PUT, and the text is shortened from this copy
                    val cur = getEvent(c, id)
                    val desc = if (cur.isNull("description")) null else cur.optString("description")
                    val s = (if (pct == 0) SessionRules.cutToFit(desc, overSec) else SessionRules.shorten(desc, pct)) ?: throw IllegalStateException("The workout changed in intervals.icu; open it again")
                    val oldMoving = if (cur.isNull("moving_time")) 0 else cur.optInt("moving_time")
                    val newMoving = SessionRules.newMovingSeconds(oldMoving, s)
                    val after = JSONObject().put("description", s.text).put("moving_time", newMoving)
                    val day = cur.optString("start_date_local").take(10).ifBlank { w.date }
                    val r = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), day, FixLog.Why.PLAN_CHANGE, FixLog.Kind.EVENT, id.toString(),
                        (if (pct == 0) "Cut to fit (${s.note})" else "Shorten $pct%") + ": ${cur.optString("name").ifBlank { w.name }}", cur, after)
                    FixWrite.recorded(app, r) { api.updateEventDuration(id, newMoving, s.text) }
                    r
                }
                // intervals.icu's own planned load for the new workout, read back
                val now = runCatching { getEvent(c, id) }.getOrNull()
                val load = now?.let { loadOf(it) }
                val secs = now?.takeIf { !it.isNull("moving_time") }?.optInt("moving_time")?.takeIf { it > 0 } ?: rec.after?.optInt("moving_time") ?: 0
                DebugLog.decision(app, "session sheet: event $id '${w.name}' shortened $pct% (${Fmt.durSec(secs)}, load ${load ?: "?"})")
                done(a, (if (pct == 0) "Cut “${w.name}” to fit" else "Shortened “${w.name}” by $pct%") + ": now ${Fmt.durSec(secs)}" +
                    (if (load != null) ", planned load $load" + (loadBefore?.let { " (was $it)" } ?: "") else ", planned load not updated yet in intervals.icu") + ".", {
                    FixLog.undo(app, rec)
                    "Undone: the original workout is back"
                }, onChange)
            } catch (e: Exception) { fail(a, e) }
        }.start()
    }
}
