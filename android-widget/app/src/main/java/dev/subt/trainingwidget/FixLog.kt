package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.LocalDate

/**
 * "Fixed by Training Today": every write the app makes to intervals.icu (gym fixes, load fills, run ratings, pairings, deletions,
 * planned-load copies, training-max description updates, plan changes) is one [Rec] with the values before and after, so it can be
 * listed, and put back with Undo (not for deletions). Stored as JSON in the app's files, newest last.
 */
object FixLog {
    enum class Kind { ACTIVITY, EVENT, EVENT_CREATED, ACTIVITY_DELETED, ACTIVITY_CREATED, NOTE, EVENT_DELETED }

    enum class Why(val label: String) {
        GYM_FIX("Gym fix"), PAIRING("Paired with plan"), LOAD_FILL("Load fill"), RUN_RATING("Run rating"), DUPLICATE("Duplicate removed"),
        PLANNED_LOAD("Planned load copied"), TM_UPDATE("Training max"), PLAN_CHANGE("Plan change"), HEVY("Hevy"), MANUAL_GYM("Gym from Strava"), GYM_ROLL("Gym moved"), OTHER("Change")
    }

    /**
     * [before] / [after] hold the changed fields under their intervals.icu names (name, type, moving_time, icu_training_load,
     * description, paired_event_id; events: name, description, icu_training_load). A null value is stored as JSON null.
     * [batch]: records written by one bulk run share an id and show as one row.
     */
    class Rec(
        val id: String, val at: Long, val date: String, val why: Why, val kind: Kind, val target: String, val title: String,
        val before: JSONObject?, val after: JSONObject?, val undone: Boolean = false, val batch: String? = null, val note: String? = null,
    ) {
        val undoable get() = !undone && (kind == Kind.ACTIVITY || kind == Kind.EVENT || kind == Kind.EVENT_CREATED || kind == Kind.ACTIVITY_CREATED || kind == Kind.EVENT_DELETED)
        val cannotUndo get() = kind == Kind.ACTIVITY_DELETED

        fun toJson(): JSONObject = JSONObject().put("id", id).put("at", at).put("d", date).put("w", why.name).put("k", kind.name).put("t", target).put("ti", title)
            .putOpt("b", before).putOpt("a", after).put("u", undone).putOpt("ba", batch).putOpt("n", note)

        companion object {
            fun fromJson(o: JSONObject) = Rec(
                o.optString("id"), o.optLong("at"), o.optString("d"),
                Why.entries.firstOrNull { it.name == o.optString("w") } ?: Why.OTHER,
                Kind.entries.firstOrNull { it.name == o.optString("k") } ?: Kind.NOTE,
                o.optString("t"), o.optString("ti"), o.optJSONObject("b"), o.optJSONObject("a"), o.optBoolean("u"),
                o.optString("ba").ifBlank { null }, o.optString("n").ifBlank { null },
            )
        }
    }

    const val CAP = 2000
    /** Bulk runs (history load fill) can be bigger than the normal log; they are trimmed separately. */
    const val CAP_BULK = 6000

    fun newId(): String = java.util.UUID.randomUUID().toString().take(12)

    /** Keeps the newest [CAP] normal records and the newest [CAP_BULK] bulk records, in order. */
    fun trim(list: List<Rec>, cap: Int = CAP, capBulk: Int = CAP_BULK): List<Rec> {
        val normal = list.filter { it.batch == null }; val bulk = list.filter { it.batch != null }
        val dropN = (normal.size - cap).coerceAtLeast(0); val dropB = (bulk.size - capBulk).coerceAtLeast(0)
        if (dropN == 0 && dropB == 0) return list
        val dn = normal.take(dropN).toHashSet(); val db = bulk.take(dropB).toHashSet()
        return list.filter { it !in dn && it !in db }
    }

    // ---------------------------------------------------------------- text

    private fun fieldLabel(k: String) = when (k) {
        "name" -> "name"; "type" -> "type"; "moving_time" -> "time"; "icu_training_load" -> "load"
        "description" -> "description"; "paired_event_id" -> "pairing"; "start_date_local" -> "date"; else -> k
    }

    private fun show(k: String, o: JSONObject?): String {
        if (o == null || !o.has(k) || o.isNull(k)) return when (k) { "paired_event_id" -> "not paired"; "icu_training_load" -> "none"; "type" -> "no type"; "description" -> "empty"; else -> "none" }
        return when (k) {
            "moving_time" -> o.optInt(k).let { if (it <= 0) "0 min" else "${it / 60} min" }
            "paired_event_id" -> "paired with plan"
            "start_date_local" -> o.optString(k).take(10)
            "description" -> o.optString(k).ifBlank { "empty" }.replace(Regex("\\s+"), " ").let { if (it.length > 60) it.take(57) + "…" else it }
            "name", "type" -> o.optString(k).ifBlank { "none" }
            else -> o.opt(k).toString().removeSuffix(".0")
        }
    }

    /** "load 0 → 5 · type no type → WeightTraining": what changed, before → after. */
    fun describe(r: Rec): String {
        if (r.kind == Kind.ACTIVITY_DELETED) {
            val b = r.before
            val had = listOfNotNull(b?.optString("name")?.ifBlank { null }, b?.optInt("moving_time")?.takeIf { it > 0 }?.let { "${it / 60} min" }).joinToString(", ")
            return "removed duplicate" + (if (had.isNotEmpty()) " ($had)" else "") + " (can't be undone)"
        }
        if (r.kind == Kind.ACTIVITY_CREATED) return "added gym activity ${r.after?.optString("name")?.ifBlank { null } ?: r.title}" +
            (r.after?.optInt("moving_time")?.takeIf { it > 0 }?.let { " (${it / 60} min)" } ?: "") +
            (r.after?.optInt("icu_training_load")?.takeIf { it > 0 }?.let { ", load $it" } ?: "") + " (the Strava copy is read-only)"
        if (r.kind == Kind.EVENT_DELETED) return "dropped planned session " + (r.before?.optString("name")?.ifBlank { null } ?: r.title) + (r.note?.let { " ($it)" } ?: "")
        if (r.kind == Kind.EVENT_CREATED) return "added planned session " + (r.after?.optString("name")?.ifBlank { null } ?: r.title)
        if (r.kind == Kind.NOTE) return r.note ?: r.title
        val keys = (r.after?.keys()?.asSequence()?.toList() ?: emptyList()).filter { it != "elapsed_time" }
        if (keys.isEmpty()) return r.note ?: r.title
        return keys.joinToString(" · ") { k -> "${fieldLabel(k)} ${show(k, r.before)} → ${show(k, r.after)}" }
    }

    /** One text line for the short history card: "2026-11-28 Gym fix: load none → 5". */
    fun line(r: Rec): String = "${r.date} ${r.why.label}: ${describe(r)}"

    /** The write that puts the record's fields back (JSON nulls where there was nothing). [zeroPair]: unpair with 0 instead of null. */
    fun undoBody(r: Rec, zeroPair: Boolean = false): JSONObject {
        val b = JSONObject()
        val before = r.before ?: JSONObject()
        for (k in (r.after?.keys()?.asSequence()?.toList() ?: before.keys().asSequence().toList())) {
            val v = if (before.has(k) && !before.isNull(k)) before.get(k) else JSONObject.NULL
            b.put(k, if (k == "paired_event_id" && v == JSONObject.NULL && zeroPair) 0 else v)
        }
        return b
    }

    // ---------------------------------------------------------------- storage

    private fun file(ctx: Context) = File(ctx.filesDir, "fixes.json")

    @Synchronized private fun read(ctx: Context): List<Rec> = runCatching {
        val a = JSONArray(file(ctx).readText())
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { Rec.fromJson(it) }
    }.getOrDefault(emptyList())

    @Synchronized private fun write(ctx: Context, list: List<Rec>) {
        runCatching { file(ctx).writeText(JSONArray().apply { trim(list).forEach { put(it.toJson()) } }.toString()) }
    }

    /** Oldest first. */
    fun all(ctx: Context): List<Rec> = read(ctx)
    fun newestFirst(ctx: Context): List<Rec> = read(ctx).asReversed()

    @Synchronized fun add(ctx: Context, vararg recs: Rec) { write(ctx, read(ctx) + recs) }
    @Synchronized fun addAll(ctx: Context, recs: List<Rec>) { if (recs.isNotEmpty()) write(ctx, read(ctx) + recs) }

    @Synchronized fun markUndone(ctx: Context, ids: Set<String>) {
        write(ctx, read(ctx).map { r -> if (r.id in ids) Rec(r.id, r.at, r.date, r.why, r.kind, r.target, r.title, r.before, r.after, true, r.batch, r.note) else r })
    }

    /** Activities / events whose change was undone: the automatic writers leave them alone afterwards. */
    fun undoneTargets(ctx: Context): Set<String> = read(ctx).filter { it.undone }.map { it.target }.toSet()

    fun note(ctx: Context, why: Why, text: String, date: String = LocalDate.now().toString()) =
        add(ctx, Rec(newId(), System.currentTimeMillis(), date, why, Kind.NOTE, "", text, null, null, note = text))

    // ---------------------------------------------------------------- undo (network)

    /** Puts one record's previous values back in intervals.icu. Throws for deletions, notes and anything already undone. */
    fun undo(ctx: Context, r: Rec) {
        if (r.cannotUndo) throw IllegalStateException("A removed activity can't be undone")
        if (!r.undoable) throw IllegalStateException("Nothing to undo")
        val creds = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        val api = GymIcu(creds)
        when (r.kind) {
            Kind.ACTIVITY -> try { api.putActivity(r.target, undoBody(r)) } catch (e: IOException) {
                if (r.after?.has("paired_event_id") == true) api.putActivity(r.target, undoBody(r, zeroPair = true)) else throw e
            }
            Kind.EVENT -> api.putEvent(r.target.toLong(), undoBody(r))
            Kind.EVENT_CREATED -> IcuApi(creds).deleteEvent(r.target.toLong())
            Kind.ACTIVITY_CREATED -> api.deleteActivity(r.target)
            Kind.EVENT_DELETED -> api.createEventRaw(r.before ?: throw IllegalStateException("Nothing to restore"))
            else -> {}
        }
        markUndone(ctx, setOf(r.id))
    }

    /** Undoes every undoable record of one bulk run; returns how many were put back. */
    fun undoBatch(ctx: Context, batch: String): Int {
        val creds = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        val api = GymIcu(creds)
        val done = HashSet<String>()
        try {
            for (r in read(ctx).filter { it.batch == batch && it.undoable }) { api.putActivity(r.target, undoBody(r)); done += r.id }
        } finally { markUndone(ctx, done) }
        return done.size
    }
}

/** The writers: each reads the previous values first, writes, then logs a [FixLog.Rec]. A failed write logs nothing. */
object FixWrite {
    private fun previous(current: JSONObject, keys: Iterable<String>): JSONObject {
        val b = JSONObject()
        for (k in keys) b.put(k, if (current.has(k) && !current.isNull(k)) current.get(k) else JSONObject.NULL)
        return b
    }

    /** [knownBefore] skips the read when the caller already has the previous values (bulk runs). */
    fun activity(ctx: Context, api: GymIcu, id: String, date: String, why: FixLog.Why, title: String, body: JSONObject,
                 batch: String? = null, knownBefore: JSONObject? = null, log: Boolean = true): FixLog.Rec {
        val keys = body.keys().asSequence().toList()
        val before = knownBefore ?: previous(api.getActivity(id), keys)
        api.putActivity(id, body)
        val after = JSONObject(); for (k in keys) after.put(k, body.get(k))
        val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), date, why, FixLog.Kind.ACTIVITY, id, title, before, after, batch = batch)
        if (log) FixLog.add(ctx, rec)
        return rec
    }

    fun deleteActivity(ctx: Context, api: GymIcu, id: String, date: String, title: String) {
        val cur = runCatching { api.getActivity(id) }.getOrDefault(JSONObject())
        api.deleteActivity(id)
        FixLog.add(ctx, FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), date, FixLog.Why.DUPLICATE, FixLog.Kind.ACTIVITY_DELETED, id, title,
            previous(cur, listOf("name", "type", "moving_time", "icu_training_load")), null))
    }

    /** Removes a planned session that a move replaced; its fields are kept so Undo can add it back. */
    fun dropEvent(ctx: Context, api: GymIcu, id: Long, date: String, why: FixLog.Why, title: String, note: String) {
        val cur = api.getEvent(id)
        val before = previous(cur, listOf("category", "type", "name", "description", "start_date_local", "moving_time", "icu_training_load"))
        api.deleteEvent(id)
        FixLog.add(ctx, FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), date, why, FixLog.Kind.EVENT_DELETED, id.toString(), title, before, null, note = note))
    }

    fun event(ctx: Context, api: GymIcu, id: Long, date: String, why: FixLog.Why, title: String, body: JSONObject) {
        val keys = body.keys().asSequence().toList()
        val cur = api.getEvent(id)
        // standing rule: a rewritten description never changes the length of a scheduled run or its steps
        if (body.has("description") && cur.optString("type").contains("Run", ignoreCase = true) &&
            !PowerBars.sameStepLengths(if (cur.isNull("description")) null else cur.optString("description"), body.optString("description")))
            throw IllegalStateException("Refused: this would change the length of the scheduled workout or its steps")
        val before = previous(cur, keys)
        api.putEvent(id, body)
        val after = JSONObject(); for (k in keys) after.put(k, body.get(k))
        FixLog.add(ctx, FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), date, why, FixLog.Kind.EVENT, id.toString(), title, before, after))
    }
}
