package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONObject
import java.net.URLEncoder
import java.time.LocalDate
import java.util.Locale

/**
 * The planner's reads and writes. Reading takes intervals.icu's own Fitness, Fatigue and daily loads, the planned calendar and
 * your workout library. Writing happens only from the Apply button after you confirm: every changed event's old name, steps
 * and time are kept first, Undo puts them back, and Undo removes only the events this apply created.
 */
object PlannerFlow {
    const val HISTORY_DAYS = 70L
    const val AHEAD_WEEKS = 13L

    private fun ath(c: Credentials) = URLEncoder.encode(c.athleteId, "UTF-8")
    private fun num(o: JSONObject, k: String): Double? = if (!o.has(k) || o.isNull(k)) null else o.optDouble(k).takeIf { !it.isNaN() }
    private fun str(o: JSONObject, k: String): String? = if (!o.has(k) || o.isNull(k)) null else o.optString(k).takeIf { it.isNotBlank() }

    fun row(o: JSONObject): Planner.Row? {
        val d = runCatching { LocalDate.parse(o.optString("id")) }.getOrNull() ?: return null
        val c = num(o, "ctl") ?: return null; val a = num(o, "atl") ?: return null
        val fit = num(o, "ctlLoad") ?: 0.0
        return Planner.Row(d, c, a, fit, num(o, "atlLoad") ?: fit)
    }

    fun event(o: JSONObject): Planner.Ev? {
        val cat = o.optString("category")
        if (cat != "WORKOUT" && !cat.startsWith("RACE")) return null
        val d = runCatching { LocalDate.parse(o.optString("start_date_local").take(10)) }.getOrNull() ?: return null
        return Planner.Ev(o.optLong("id"), d, o.optString("type"), o.optString("name"), o.optInt("moving_time", 0), num(o, "icu_training_load") ?: 0.0,
            str(o, "description"), paired = str(o, "paired_activity_id") != null, race = cat.startsWith("RACE"))
    }

    /** Reads everything the planner needs (blocking) and keeps a copy. */
    fun fetch(ctx: Context, today: LocalDate = LocalDate.now()): Planner.Data {
        val creds = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        val api = IcuApi(creds)
        val end = today.plusWeeks(AHEAD_WEEKS)
        val rows = api.fetchWellnessRange(today.minusDays(HISTORY_DAYS), end).mapNotNull { row(it) }.sortedBy { it.date }
        val events = api.fetchEventsRaw(today, end).mapNotNull { event(it) }
        val lib = (runCatching { Library.fetch(ctx, creds) }.getOrNull() ?: Library.cached(ctx))?.second.orEmpty()
            .map { Planner.Lib(it.name, it.type, it.seconds, it.load?.toDouble(), it.description) }
        val factors = Prefs.snapshot(ctx)?.loadFactors?.takeIf { it.isNotEmpty() } ?: LoadFactors.current
        return Planner.Data(today, rows, events, lib, factors).also { PlannerStore.saveData(ctx, it) }
    }

    // ---------------------------------------------------------------- apply and undo

    /** [gone]: an event you have since deleted is fine to skip (Undo has nothing to put back there). */
    private fun put(c: Credentials, id: Long, name: String, description: String?, seconds: Int?, gone: Boolean = false) {
        val body = JSONObject().put("name", name).put("description", description ?: "")
        if (seconds != null && seconds > 0) body.put("moving_time", seconds)
        IcuHttp.request(c, "PUT", "/athlete/${ath(c)}/events/$id", body, okOn404 = gone)
    }

    private fun create(c: Credentials, a: Planner.Change.Add): Long {
        val start = String.format(Locale.US, "%sT%02d:%02d:00", a.date, a.startMin / 60, a.startMin % 60)
        val body = JSONObject().put("category", "WORKOUT").put("type", a.type).put("start_date_local", start).put("name", a.name).put("moving_time", a.minutes * 60)
        if (!a.description.isNullOrBlank()) body.put("description", a.description)
        return JSONObject(IcuHttp.request(c, "POST", "/athlete/${ath(c)}/events", body)).getLong("id")
    }

    /** Writes a scenario's changes. Stops at the first failure and puts back what it had done. */
    fun apply(ctx: Context, label: String, changes: List<Planner.Change>): String = IcuWriteLock.hold {
        if (PreviewStore.active(ctx)) throw IllegalStateException(PreviewStore.NOTHING_SAVED)
        val c = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        if (PlannerStore.undo(ctx) != null) throw IllegalStateException("Undo the last plan first, or it could not be put back")
        val todo = changes.filter { it.writes }
        if (todo.isEmpty()) throw IllegalStateException("Nothing to change")
        val changed = ArrayList<PlannerStore.Old>(); val created = ArrayList<Long>()
        // kept after every write, so a stop half-way can still be undone
        fun keep() = PlannerStore.saveUndo(ctx, PlannerStore.UndoRec(LocalDate.now().toString(), label, changed.toList(), created.toList()))
        try {
            for (ch in todo) when (ch) {
                is Planner.Change.Swap -> {
                    changed += PlannerStore.Old(ch.ev.id, ch.ev.name, ch.ev.description, ch.ev.seconds); keep()
                    put(c, ch.ev.id, ch.to.name, ch.to.description, ch.to.seconds)
                }
                is Planner.Change.Resize -> {
                    changed += PlannerStore.Old(ch.ev.id, ch.ev.name, ch.ev.description, ch.ev.seconds); keep()
                    put(c, ch.ev.id, ch.newName, ch.newDescription, ch.toMin * 60)
                }
                is Planner.Change.Add -> { created += create(c, ch); keep() }
                is Planner.Change.Slip -> Unit
            }
        } catch (e: Exception) {
            val left = revert(c, changed, created)
            PlannerStore.saveUndo(ctx, if (left == 0) null else PlannerStore.UndoRec(LocalDate.now().toString(), label, changed, created))
            throw e
        }
        DebugLog.decision(ctx, "planner: '$label' applied, ${changed.size} changed, ${created.size} added (tap)")
        Refresh.now(ctx.applicationContext, replace = true)
        "Applied in intervals.icu: ${changed.size} changed, ${created.size} added"
    }

    private fun revert(c: Credentials, changed: List<PlannerStore.Old>, created: List<Long>): Int {
        var failed = 0
        for (o in changed.reversed()) try { put(c, o.id, o.name, o.description, o.seconds, gone = true) } catch (e: Exception) { failed++ }
        for (id in created) try { IcuHttp.request(c, "DELETE", "/athlete/${ath(c)}/events/$id", okOn404 = true) } catch (e: Exception) { failed++ }
        return failed
    }

    /** Puts names, steps and times back and removes only the events the apply created. */
    fun undo(ctx: Context): String = IcuWriteLock.hold {
        val rec = PlannerStore.undo(ctx) ?: throw IllegalStateException("Nothing to undo")
        val c = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        val failed = revert(c, rec.changed, rec.created)
        if (failed == 0) PlannerStore.saveUndo(ctx, null)
        DebugLog.decision(ctx, "planner: '${rec.label}' undone, $failed failed (tap)")
        Refresh.now(ctx.applicationContext, replace = true)
        if (failed > 0) throw java.io.IOException("$failed change(s) couldn't be undone; try again")
        "Undone: everything is back as it was"
    }
}
