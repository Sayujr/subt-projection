package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Undo left this event alone, because you edited it or did it after the app changed it. */
class KeptException(message: String) : IllegalStateException(message)

/**
 * Calendar changes one tap makes together (a plan, a Fitness suggestion, a swap). Every write is a [FixLog] record with the values before
 * it, stored before the write goes out; the records of one tap share a batch id, so any earlier set can still be undone, not only the last.
 * Undo reads each event again first and never overwrites an event you edited, or did, since.
 */
object IcuSets {
    enum class Owner(val prefix: String) { PLAN("plan-"), FITNESS("fit-"), SWAP("swap-"), RACE("race-"), TEST("test-") }

    /** Records Undo left alone: out of their set, still in the change log. */
    private const val KEPT = "kept-"

    fun newId(o: Owner) = o.prefix + FixLog.newId()
    fun owns(r: FixLog.Rec): Boolean = r.batch?.let { b -> b.startsWith(KEPT) || Owner.entries.any { b.startsWith(it.prefix) } } == true

    class Group(val id: String, val at: Long, val label: String, val recs: List<FixLog.Rec>) {
        val changed get() = recs.count { it.kind == FixLog.Kind.EVENT }
        val created get() = recs.count { it.kind == FixLog.Kind.EVENT_CREATED }
        val day: String get() = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate().toString()
    }

    /** The sets of [o] that can still be undone (7 days), newest first. Pure. */
    fun groups(all: List<FixLog.Rec>, o: Owner, today: LocalDate = LocalDate.now()): List<Group> =
        all.filter { it.batch?.startsWith(o.prefix) == true && it.undoable }.groupBy { it.batch!! }
            .map { (id, l) -> Group(id, l.minOf { it.at }, l.firstNotNullOfOrNull { it.note } ?: "", l) }
            .filter { UndoWindow.valid(it.day, today) }.sortedByDescending { it.at }

    fun groups(ctx: Context, o: Owner): List<Group> = groups(FixLog.all(ctx), o)

    // ---------------------------------------------------------------- is it still as the app left it?

    enum class Look { SAME, GONE, BACK, EDITED, DONE }

    private val TEXT_KEYS = listOf("name", "description", "start_date_local")
    private fun norm(o: JSONObject?, k: String): String =
        if (o == null || !o.has(k) || o.isNull(k)) "" else o.get(k).toString().replace("\r", "").lines().joinToString("\n") { it.trim() }.trim()
    private fun same(a: JSONObject?, b: JSONObject?, keys: List<String>) = keys.all { norm(a, it) == norm(b, it) }

    /**
     * The event now ([cur], null = gone) against what the app wrote. Name, text and day decide; the time only for an event without text,
     * because intervals.icu works the time out from the steps. Pure.
     */
    fun look(r: FixLog.Rec, cur: JSONObject?): Look {
        if (cur == null) return Look.GONE
        val after = r.after ?: JSONObject()
        val keys = TEXT_KEYS.filter { after.has(it) } + (if (after.has("moving_time") && norm(cur, "description").isEmpty()) listOf("moving_time") else emptyList())
        if (r.kind == FixLog.Kind.EVENT && keys.isNotEmpty() && same(r.before, cur, keys)) return Look.BACK
        if (norm(cur, "paired_activity_id").isNotEmpty()) return Look.DONE
        return if (same(after, cur, keys)) Look.SAME else Look.EDITED
    }

    /** What [FixLog.undo] asks before it puts one of these records back: true = nothing left to write. Throws [KeptException]. */
    internal fun settled(creds: Credentials, r: FixLog.Rec): Boolean {
        // a removed event is gone because the app removed it: Undo puts it back
        if (r.kind == FixLog.Kind.EVENT_DELETED) return false
        val id = r.target.toLongOrNull() ?: return false
        return when (look(r, event(creds, id))) {
            Look.GONE, Look.BACK -> true
            Look.SAME -> false
            Look.EDITED -> throw KeptException("You edited this in intervals.icu after the change, so it was left alone")
            Look.DONE -> throw KeptException("This session is done already, so it was left alone")
        }
    }

    // ---------------------------------------------------------------- writing (each change is recorded before it goes out)

    private fun path(c: Credentials) = "/athlete/${URLEncoder.encode(c.athleteId, "UTF-8")}/events"

    /** The event as intervals.icu has it now, or null when it is gone. A failed read throws: it never looks like an empty workout. */
    fun event(c: Credentials, id: Long): JSONObject? =
        IcuHttp.request(c, "GET", "${path(c)}/$id", okOn404 = true).takeIf { it.isNotBlank() }?.let { JSONObject(it) }

    fun text(o: JSONObject): String? = if (o.isNull("description")) null else o.optString("description").takeIf { it.isNotBlank() }

    /** Changes [body]'s fields on an event just read as [cur]. */
    fun change(ctx: Context, c: Credentials, batch: String, label: String, cur: JSONObject, body: JSONObject): FixLog.Rec {
        val id = cur.getLong("id")
        val keys = body.keys().asSequence().toMutableList()
        // an event without steps keeps the load it was given by hand; one with steps is scored by intervals.icu
        if (PowerBars.parseDescription(text(cur)).none { it.seconds > 0 } && !cur.isNull("icu_training_load") && body.has("description")) keys += "icu_training_load"
        val before = FixWrite.previous(cur, keys)
        fun rec(rid: String, at: Long, after: JSONObject) = FixLog.Rec(rid, at, cur.optString("start_date_local").take(10), FixLog.Why.PLAN_CHANGE, FixLog.Kind.EVENT,
            id.toString(), cur.optString("name"), before, after, batch = batch, note = label)
        val first = rec(FixLog.newId(), System.currentTimeMillis(), JSONObject(body.toString()).apply { if ("icu_training_load" in keys && !has("icu_training_load")) put("icu_training_load", JSONObject.NULL) })
        val answer = FixWrite.recorded(ctx, first) { IcuHttp.request(c, "PUT", "${path(c)}/$id", body) }
        // what intervals.icu really stored: that is what Undo compares with
        val got = runCatching { JSONObject(answer) }.getOrNull()?.takeIf { it.has("name") || it.has("start_date_local") } ?: return first
        return rec(first.id, first.at, FixWrite.previous(got, keys)).also { FixLog.replace(ctx, it) }
    }

    /** Adds an event. When the answer is lost, the calendar is read to see whether it was made, so nothing is left without a record. */
    fun create(ctx: Context, c: Credentials, batch: String, label: String, body: JSONObject): FixLog.Rec {
        val date = body.getString("start_date_local").take(10)
        val known = JSONArray(alike(c, body).map { it.optLong("id") })
        val pending = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), date, FixLog.Why.PLAN_CHANGE, FixLog.Kind.EVENT_CREATED, "", body.optString("name"),
            JSONObject().put("known", known), JSONObject(body.toString()), batch = batch, note = label, pending = true)
        FixLog.addChecked(ctx, pending)
        val made = try { JSONObject(IcuHttp.request(c, "POST", path(c), body)) } catch (e: Exception) {
            if (FixWrite.refused(e)) { FixLog.remove(ctx, pending.id); throw e }
            runCatching { find(c, pending) }.getOrNull() ?: throw e
        }
        return settle(ctx, pending, made)
    }

    private fun settle(ctx: Context, p: FixLog.Rec, made: JSONObject): FixLog.Rec {
        val keys = listOf("name", "type", "description", "start_date_local", "moving_time", "icu_training_load")
        val r = FixLog.Rec(p.id, p.at, p.date, p.why, p.kind, made.getLong("id").toString(), p.title, null, FixWrite.previous(made, keys), batch = p.batch, note = p.note)
        FixLog.replace(ctx, r)
        runCatching { DayCache.forgetTotals(r.date) }
        return r
    }

    /** Events on that day with the same name, sport and start as [body]. */
    private fun alike(c: Credentials, body: JSONObject): List<JSONObject> {
        val d = LocalDate.parse(body.getString("start_date_local").take(10))
        return IcuApi(c).fetchEventsRaw(d, d).filter { same(it, body, listOf("name", "type", "start_date_local")) }
    }

    /** The event behind a record whose answer never came: one that looks like it and was not there before. Null: it was never made. */
    private fun find(c: Credentials, r: FixLog.Rec): JSONObject? {
        val k = r.before?.optJSONArray("known") ?: JSONArray()
        val known = (0 until k.length()).map { k.optLong(it) }.toSet()
        return alike(c, r.after ?: return null).firstOrNull { it.optLong("id") !in known }
    }

    // ---------------------------------------------------------------- undo

    class Undone(val back: Int, val kept: List<String>, val failed: Int, val why: String?) {
        fun text(): String = when {
            kept.isEmpty() -> "Undone: everything is back as it was"
            else -> "Undone: $back put back. Left alone because you edited or did ${if (kept.size == 1) "it" else "them"} since: " + kept.take(3).joinToString(", ") + (if (kept.size > 3) " and ${kept.size - 3} more" else "")
        }
    }

    /** A later change wrote the same field of one of the same events, so [g] can't go back before it does. Pure. */
    fun blockedBy(all: List<FixLog.Rec>, g: Group): Boolean {
        fun fields(r: FixLog.Rec) = r.after?.keys()?.asSequence()?.map { r.target + " " + it }?.toSet().orEmpty()
        val mine = g.recs.filter { it.kind == FixLog.Kind.EVENT }.flatMap { fields(it) }.toSet()
        val last = all.indexOfLast { it.batch == g.id }
        return all.drop(last + 1).any { r -> r.undoable && r.kind == FixLog.Kind.EVENT && r.batch?.startsWith(KEPT) != true && fields(r).any { it in mine } }
    }

    /** Undoes one set, newest change first. What went back stays back, what failed can be tried again, what you edited since is left. */
    fun undo(ctx: Context, g: Group): Undone = IcuWriteLock.hold {
        PreviewAsk.check(ctx, undo = true)
        val c = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        var back = 0; var failed = 0; var why: String? = null
        val kept = ArrayList<FixLog.Rec>()
        if (blockedBy(FixLog.all(ctx), g)) throw IllegalStateException("A newer change is on top of this one: undo that first")
        for (r0 in FixLog.all(ctx).filter { it.batch == g.id && it.undoable }.reversed()) try {
            var r = r0
            if (r.kind == FixLog.Kind.EVENT_CREATED && r.target.isBlank()) {
                val made = find(c, r)
                if (made == null) { FixLog.remove(ctx, r.id); continue }
                r = settle(ctx, r, made)
            }
            FixLog.undo(ctx, r); back++
        } catch (e: KeptException) { kept += r0 } catch (e: Exception) { failed++; why = why ?: Pacing.reason(e); DebugLog.error("undo ${g.id}: ${r0.target}", e) }
        for (r in kept) FixLog.all(ctx).firstOrNull { it.id == r.id }?.let { k ->
            FixLog.replace(ctx, FixLog.Rec(k.id, k.at, k.date, k.why, k.kind, k.target, k.title, k.before, k.after, k.undone, KEPT + g.id, k.note, k.pending))
        }
        DebugLog.decision(ctx, "undo ${g.id}: $back back, ${kept.size} left alone, $failed failed (tap)")
        Undone(back, kept.map { it.title }, failed, why)
    }

    /** After a set stopped half-way: takes back what it wrote and drops those records. Returns how many could not be put back. */
    fun rollback(ctx: Context, batch: String): Int {
        val recs = FixLog.all(ctx).filter { it.batch == batch && it.undoable }
        if (recs.isEmpty()) return 0
        val u = runCatching { undo(ctx, Group(batch, recs[0].at, "", recs)) }.getOrElse { return recs.size }
        FixLog.all(ctx).filter { it.batch == batch && it.undone }.forEach { FixLog.remove(ctx, it.id) }
        return u.failed + u.kept.size
    }
}
