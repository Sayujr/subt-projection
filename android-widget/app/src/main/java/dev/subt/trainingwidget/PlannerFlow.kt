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
            str(o, "description"), paired = str(o, "paired_activity_id") != null, race = cat.startsWith("RACE"), priority = if (cat.startsWith("RACE_")) cat.removePrefix("RACE_") else "")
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

    private fun body(name: String, description: String?, seconds: Int?): JSONObject =
        JSONObject().put("name", name).put("description", description ?: "").apply { if (seconds != null && seconds > 0) put("moving_time", seconds) }

    private fun body(a: Planner.Change.Add): JSONObject = JSONObject().put("category", "WORKOUT").put("type", a.type)
        .put("start_date_local", String.format(Locale.US, "%sT%02d:%02d:00", a.date, a.startMin / 60, a.startMin % 60)).put("name", a.name).put("moving_time", a.minutes * 60)
        .apply { if (!a.description.isNullOrBlank()) put("description", a.description) }

    /**
     * Why [ch] must not be written any more, comparing what the plan was built on with the calendar [now] (read just before writing);
     * null when it still fits. Pure.
     */
    fun skip(ch: Planner.Change, now: List<JSONObject>, today: LocalDate): String? {
        if (ch.date.isBefore(today)) return "the day has passed"
        val events = now.mapNotNull { event(it) }
        val ev = when (ch) { is Planner.Change.Swap -> ch.ev; is Planner.Change.Resize -> ch.ev; else -> null }
        if (ev == null) return when {
            events.any { it.race && it.date == ch.date } -> "there is a race that day"
            ch is Planner.Change.Add && events.any { it.date == ch.date && it.name == ch.name && it.type == ch.type } -> "it is already there"
            ch.tool == Planner.Tool.DOUBLE && Doubles.weekTaken(ch.date, Planner.doubled(events, today)) -> "that week has a double"
            else -> null
        }
        val cur = events.firstOrNull { it.id == ev.id } ?: return "it is gone or on a day outside the plan"
        fun text(s: String?) = s.orEmpty().replace("\r", "").lines().joinToString("\n") { it.trim() }.trim()
        return when {
            cur.paired -> "it is done"
            cur.date != ev.date -> "you moved it"
            cur.name != ev.name || cur.seconds != ev.seconds || text(cur.description) != text(ev.description) -> "you changed it"
            else -> null
        }
    }

    /** The plan that can still be undone: [changed] and [added] events. */
    class Pending(val day: String, val label: String, val changed: Int, val added: Int)
    fun pending(ctx: Context): Pending? = IcuSets.groups(ctx, IcuSets.Owner.PLAN).firstOrNull()?.let { Pending(it.day, it.label, it.changed, it.created) }
        ?: PlannerStore.undo(ctx)?.let { Pending(it.day, it.label, it.changed.size, it.created.size) }

    /**
     * Writes a scenario's changes. The calendar is read again first, and a workout you changed, moved or did since the plan was worked
     * out is left as it is. Stops at the first failure and puts back what it had done.
     */
    fun apply(ctx: Context, label: String, changes: List<Planner.Change>): String {
        PreviewAsk.check(ctx)
        return IcuWriteLock.hold { applyLocked(ctx, label, changes) }
    }

    private fun applyLocked(ctx: Context, label: String, changes: List<Planner.Change>): String {
        val c = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        if (pending(ctx) != null) throw IllegalStateException("Undo the last plan first, or it could not be put back")
        val all = changes.filter { it.writes }
        if (all.isEmpty()) throw IllegalStateException("Nothing to change")
        val now = IcuApi(c).fetchEventsRaw(Doubles.monday(all.minOf { it.date }), Doubles.monday(all.maxOf { it.date }).plusDays(6))   // whole weeks: one double in each
        val left = all.mapNotNull { ch -> (skip(ch, now, LocalDate.now()) ?: "you travel then".takeIf { ch.tool == Planner.Tool.DOUBLE && TravelStore.isTravelling(ctx, ch.date) })?.let { ch to it } }
        val todo = all - left.map { it.first }.toSet()
        fun leftText() = if (left.isEmpty()) "" else ". Left alone: " + left.take(3).joinToString(", ") { (ch, why) ->
            val n = when (ch) { is Planner.Change.Swap -> ch.ev.name; is Planner.Change.Resize -> ch.ev.name; is Planner.Change.Add -> ch.name; is Planner.Change.Slip -> "" }
            "$n on ${Gym.dayLabel(ch.date)} ($why)" } + (if (left.size > 3) " and ${left.size - 3} more" else "")
        if (todo.isEmpty()) throw IllegalStateException("Nothing was changed" + leftText())
        val set = IcuSets.newId(IcuSets.Owner.PLAN)
        fun raw(id: Long) = now.first { it.optLong("id") == id }
        var changed = 0; var added = 0
        try {
            for (ch in todo) when (ch) {
                is Planner.Change.Swap -> { IcuSets.change(ctx, c, set, label, raw(ch.ev.id), body(ch.to.name, ch.to.description, ch.to.seconds)); changed++ }
                is Planner.Change.Resize -> { IcuSets.change(ctx, c, set, label, raw(ch.ev.id), body(ch.newName, ch.newDescription, ch.toMin * 60)); changed++ }
                is Planner.Change.Add -> { IcuSets.create(ctx, c, set, label, body(ch)); added++ }
                is Planner.Change.Slip -> Unit
            }
        } catch (e: Exception) {
            DebugLog.error("planner apply stopped", e)
            val stuck = IcuSets.rollback(ctx, set)
            throw IllegalStateException("It stopped part-way (${Pacing.reason(e)}). " + if (stuck == 0) "What was done was put back" else "$stuck change${if (stuck == 1) "" else "s"} couldn't be put back yet: tap Undo to try again")
        }
        DebugLog.decision(ctx, "planner: '$label' applied, $changed changed, $added added, ${left.size} left alone (tap)")
        Refresh.now(ctx.applicationContext, replace = true)
        return "Applied in intervals.icu: $changed changed, $added added" + leftText()
    }

    private fun revert(c: Credentials, changed: List<PlannerStore.Old>, created: List<Long>): Int {
        var failed = 0
        for (o in changed.reversed()) try { put(c, o.id, o.name, o.description, o.seconds, gone = true) } catch (e: Exception) { failed++ }
        for (id in created) try { IcuHttp.request(c, "DELETE", "/athlete/${ath(c)}/events/$id", okOn404 = true) } catch (e: Exception) { failed++ }
        return failed
    }

    /** Puts names, steps and times back and removes only the events the apply created. A workout you edited or did since is left alone. */
    fun undo(ctx: Context): String {
        val g = IcuSets.groups(ctx, IcuSets.Owner.PLAN).firstOrNull() ?: return undoOld(ctx)
        val u = IcuSets.undo(ctx, g)
        Refresh.now(ctx.applicationContext, replace = true)
        if (u.failed > 0) throw java.io.IOException("${u.failed} change(s) couldn't be undone; try again")
        return u.text()
    }

    /** A plan applied by an older version of the app. */
    private fun undoOld(ctx: Context): String = IcuWriteLock.hold {
        PreviewAsk.check(ctx, undo = true)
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
