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
    enum class Kind { ACTIVITY, EVENT, EVENT_CREATED, ACTIVITY_DELETED, ACTIVITY_CREATED, NOTE, EVENT_DELETED, WELLNESS, LIBRARY, LIBRARY_CREATED,
        /** A Hevy routine the gym logger saved changes to: [Rec.before] holds {"routine": the old routine}, Undo puts it back in Hevy. */
        HEVY_ROUTINE,
        /** An activity's laps (intervals.icu intervals) rewritten, e.g. two laps joined: [Rec.before] holds {"icu_intervals": the old list}, Undo puts it back ([LapMerge]). */
        ACTIVITY_INTERVALS }

    enum class Why(val label: String) {
        AFTER_RUN("After-run log"), COACH_NOTE("Coach note"),
        GYM_FIX("Gym fix"), PAIRING("Paired with plan"), LOAD_FILL("Load fill"), RUN_RATING("Run rating"), DUPLICATE("Duplicate removed"),
        PLANNED_LOAD("Planned load copied"), TM_UPDATE("Training max"), PLAN_CHANGE("Plan change"), HEVY("Hevy"), MANUAL_GYM("Gym from Strava"), GYM_ROLL("Gym moved"), RUN_TARGETS("Run targets"),
        TRAVEL_PLAN("Travel plan"), PROXY_WALK("Walk from steps"), STEPS_FIX("Steps fix"), FOOD("Food from Cadence"), BUILD_IN("Build-in"), BUILD_OUT("Build-out"), TAPER("Taper"), MOVED("Moved by you"), REMOVED("Removed by you"), CALENDAR("Calendar"), LIBRARY("Library"), GYM_LOG("Gym logger"), BIKE_DROP("Bike removed at 7pm"), LAPS("Laps joined"), OTHER("Change")
    }

    /**
     * [before] / [after] hold the changed fields under their intervals.icu names (name, type, moving_time, icu_training_load,
     * description, paired_event_id; events: name, description, icu_training_load). A null value is stored as JSON null.
     * [batch]: records written by one bulk run share an id and show as one row.
     */
    class Rec(
        val id: String, val at: Long, val date: String, val why: Why, val kind: Kind, val target: String, val title: String,
        val before: JSONObject?, val after: JSONObject?, val undone: Boolean = false, val batch: String? = null, val note: String? = null,
        /** Written before the PUT / DELETE went out and not yet confirmed: a kill in between leaves the record, so Undo can still put the values back. */
        val pending: Boolean = false,
    ) {
        /** A deleted activity whose full fields were saved first can be re-created ([GymIcu.recreateActivity]); older records only kept a few fields. */
        val recreatable get() = (kind == Kind.ACTIVITY_DELETED || kind == Kind.EVENT_DELETED) && before?.let { it.has("start_date_local") && !it.isNull("start_date_local") } == true
        val undoable get() = !undone && (kind == Kind.ACTIVITY || kind == Kind.EVENT || kind == Kind.EVENT_CREATED || kind == Kind.ACTIVITY_CREATED || kind == Kind.WELLNESS || kind == Kind.LIBRARY || kind == Kind.LIBRARY_CREATED || (kind == Kind.HEVY_ROUTINE && before?.has("routine") == true) ||
            (kind == Kind.ACTIVITY_INTERVALS && before?.has("icu_intervals") == true) || recreatable)
        val cannotUndo get() = kind == Kind.ACTIVITY_DELETED && !recreatable && !undone

        fun toJson(): JSONObject = JSONObject().put("id", id).put("at", at).put("d", date).put("w", why.name).put("k", kind.name).put("t", target).put("ti", title)
            .putOpt("b", before).putOpt("a", after).put("u", undone).putOpt("ba", batch).putOpt("n", note).apply { if (pending) put("pd", true) }

        companion object {
            fun fromJson(o: JSONObject) = Rec(
                o.optString("id"), o.optLong("at"), o.optString("d"),
                Why.entries.firstOrNull { it.name == o.optString("w") } ?: Why.OTHER,
                Kind.entries.firstOrNull { it.name == o.optString("k") } ?: Kind.NOTE,
                o.optString("t"), o.optString("ti"), o.optJSONObject("b"), o.optJSONObject("a"), o.optBoolean("u"),
                o.optString("ba").ifBlank { null }, o.optString("n").ifBlank { null }, o.optBoolean("pd"),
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
            "steps" -> Steps.fmt(o.optInt(k))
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
            return "removed duplicate" + (if (had.isNotEmpty()) " ($had)" else "") + (if (r.recreatable) " (Undo adds it back as a manual activity)" else " (can't be undone)")
        }
        if (r.kind == Kind.ACTIVITY_CREATED && r.why == Why.PROXY_WALK) return "added walk from steps" +
            (r.after?.optInt("moving_time")?.takeIf { it > 0 }?.let { " (${it / 60} min" } ?: " (") +
            (r.after?.optInt("icu_training_load")?.let { ", load $it)" } ?: ")")
        if (r.kind == Kind.HEVY_ROUTINE) return r.note ?: "changed Hevy routine ${r.title}"
        if (r.kind == Kind.ACTIVITY_INTERVALS) return r.note ?: "changed the laps of ${r.title}"
        if (r.kind == Kind.ACTIVITY_CREATED && r.why == Why.GYM_LOG) return "uploaded gym session ${r.after?.optString("name")?.ifBlank { null } ?: r.title}" +
            (r.after?.optInt("moving_time")?.takeIf { it > 0 }?.let { " (${it / 60} min, heart rate from the H10)" } ?: "")
        if (r.kind == Kind.ACTIVITY_CREATED) return "added gym activity ${r.after?.optString("name")?.ifBlank { null } ?: r.title}" +
            (r.after?.optInt("moving_time")?.takeIf { it > 0 }?.let { " (${it / 60} min)" } ?: "") +
            (r.after?.optInt("icu_training_load")?.takeIf { it > 0 }?.let { ", load $it" } ?: "") + " (the Strava copy is read-only)"
        if (r.why == Why.COACH_NOTE) return r.note ?: "Coach notes"
        if (r.kind == Kind.EVENT_DELETED) return "removed planned session " + (r.before?.optString("name")?.ifBlank { null } ?: r.title) + " (Undo puts it back)"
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

    /** Records in the file, and whether the file could be read at all (false: damaged with no backup; it is set aside before the next write). */
    @Synchronized private fun load(ctx: Context): Pair<List<Rec>, Boolean> {
        val r = SafeFile.read(file(ctx))
        if (r.recoveredFromBackup) DebugLog.log(null, DebugLog.ERR, "fix log: fixes.json was damaged, recovered from fixes.json.bak")
        val a = r.array
        if (a == null) { DebugLog.log(null, DebugLog.ERR, "fix log: fixes.json is damaged and there is no backup; it is kept aside and not overwritten"); return emptyList<Rec>() to false }
        val recs = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o -> runCatching { Rec.fromJson(o) }.getOrNull() }
        return recs to true
    }

    private fun read(ctx: Context): List<Rec> = load(ctx).first

    /** The records to add to: a damaged file with no backup is moved aside (never overwritten and never read as empty). */
    @Synchronized private fun forWrite(ctx: Context): List<Rec> {
        val (list, ok) = load(ctx)
        if (!ok) {
            val f = file(ctx)
            runCatching { f.renameTo(File(f.path + ".damaged-" + System.currentTimeMillis())) }
                .onFailure { DebugLog.error("fix log: couldn't set the damaged file aside", it) }
        }
        return list
    }

    /** Atomic write (temp file, then rename; the previous good file stays as .bak). False, with the error logged, when it failed. */
    @Synchronized private fun write(ctx: Context, list: List<Rec>): Boolean =
        runCatching { SafeFile.write(file(ctx), JSONArray().apply { trim(list).forEach { put(it.toJson()) } }) }
            .onFailure { DebugLog.error("fix log: writing fixes.json failed", it) }.isSuccess

    /** Oldest first. */
    fun all(ctx: Context): List<Rec> = read(ctx)
    fun newestFirst(ctx: Context): List<Rec> = read(ctx).asReversed()

    @Synchronized fun add(ctx: Context, vararg recs: Rec) { write(ctx, forWrite(ctx) + recs) }
    @Synchronized fun addAll(ctx: Context, recs: List<Rec>) { if (recs.isNotEmpty()) write(ctx, forWrite(ctx) + recs) }

    /** Like [add], but throws when the record could not be stored: a write to intervals.icu is never made without its record. */
    @Synchronized fun addChecked(ctx: Context, rec: Rec) {
        if (!write(ctx, forWrite(ctx) + rec)) throw IOException("Couldn't record the change, so it wasn't made")
    }

    /** Replaces the record with the same id (used to confirm a pending record). */
    @Synchronized fun replace(ctx: Context, rec: Rec) { write(ctx, forWrite(ctx).map { if (it.id == rec.id) rec else it }) }

    /** Drops a record whose write did not happen. */
    @Synchronized fun remove(ctx: Context, id: String) { write(ctx, forWrite(ctx).filter { it.id != id }) }

    @Synchronized fun markUndone(ctx: Context, ids: Set<String>) {
        write(ctx, forWrite(ctx).map { r -> if (r.id in ids) Rec(r.id, r.at, r.date, r.why, r.kind, r.target, r.title, r.before, r.after, true, r.batch, r.note) else r })
    }

    private val EVENT_KINDS = setOf(Kind.EVENT, Kind.EVENT_CREATED, Kind.EVENT_DELETED)

    /** Points the event records (other than [except]) that target event [from] at [to]: a restored event comes back under a new id. */
    @Synchronized fun retarget(ctx: Context, from: String, to: String, except: String) {
        if (from == to) return
        write(ctx, forWrite(ctx).map { r -> if (r.id != except && r.kind in EVENT_KINDS && r.target == from) retargeted(r, to) else r })
    }

    /** [r] pointing at [to] (pure, for tests). */
    fun retargeted(r: Rec, to: String) = Rec(r.id, r.at, r.date, r.why, r.kind, to, r.title, r.before, r.after, r.undone, r.batch, r.note, r.pending)

    /** Activities / events whose change was undone: the automatic writers leave them alone afterwards. */
    fun undoneTargets(ctx: Context): Set<String> = read(ctx).filter { it.undone }.map { it.target }.toSet()

    /** Days whose removed Hevy placeholder was put back with Undo: the automatic removal leaves those days alone afterwards. */
    fun undoneDeleteDates(ctx: Context): Set<String> = read(ctx).filter { it.undone && it.kind == Kind.ACTIVITY_DELETED }.map { it.date }.toSet()

    fun note(ctx: Context, why: Why, text: String, date: String = LocalDate.now().toString()) =
        add(ctx, Rec(newId(), System.currentTimeMillis(), date, why, Kind.NOTE, "", text, null, null, note = text))

    // ---------------------------------------------------------------- undo (network)

    /** Puts one record's previous values back in intervals.icu (a removed activity is re-created). Throws for notes and anything already undone. */
    fun undo(ctx: Context, r: Rec) {
        if (r.cannotUndo) throw IllegalStateException("This removed activity was logged before the app saved it, so it can't be put back")
        if (!r.undoable) throw IllegalStateException("Nothing to undo")
        PreviewAsk.check(ctx, undo = true)
        // a Hevy routine the gym logger changed: the old routine goes back into Hevy (no intervals.icu involved)
        if (r.kind == Kind.HEVY_ROUTINE) {
            val key = SecureKey.loadHevy(ctx) ?: throw IllegalStateException("Add your Hevy key first")
            HevyApi(key).putRoutineJson(r.target, r.before?.optJSONObject("routine") ?: throw IllegalStateException("Nothing saved to put back"))
            markUndone(ctx, setOf(r.id))
            return
        }
        val creds = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        val api = GymIcu(creds)
        // part of a plan, a suggestion or a swap: an event you edited or did since is left alone
        if (IcuSets.owns(r) && IcuSets.settled(creds, r)) { markUndone(ctx, setOf(r.id)); return }
        // a day's Coach notes: later additions sit on top of earlier ones, so only the text this record left is put back
        if (r.why == Why.COACH_NOTE) when (IcuSets.look(r, IcuSets.event(creds, r.target.toLongOrNull() ?: throw IllegalStateException("The note's id isn't known (the write's answer never came): check intervals.icu")))) {
            IcuSets.Look.GONE, IcuSets.Look.BACK -> { markUndone(ctx, setOf(r.id)); return }
            IcuSets.Look.SAME -> {}
            else -> throw KeptException("The note was changed after this, so it was left alone. Undo the newer coach note of that day first")
        }
        when (r.kind) {
            Kind.ACTIVITY -> try { api.putActivity(r.target, undoBody(r)) } catch (e: IOException) {
                if (r.after?.has("paired_event_id") == true) api.putActivity(r.target, undoBody(r, zeroPair = true)) else throw e
            }
            Kind.EVENT -> api.putEvent(r.target.toLong(), undoBody(r))
            // a day's wellness (the steps fix): only the fields the fix wrote are put back, then the stored count follows
            Kind.WELLNESS -> {
                IcuApi(creds).updateWellness(r.date, undoBody(r))
                r.before?.takeIf { it.has("steps") && !it.isNull("steps") }?.let { runCatching { StepsStore.merge(ctx, mapOf(r.date to it.getInt("steps"))) } }
            }
            Kind.EVENT_CREATED -> IcuApi(creds).deleteEvent(r.target.toLongOrNull() ?: throw IllegalStateException("The event's id isn't known (the write's answer never came): check intervals.icu"))
            Kind.ACTIVITY_CREATED -> api.deleteActivity(r.target)
            // the workout library: an edit or a folder move puts the old fields back; a workout the app added goes to Trash (never deleted)
            Kind.LIBRARY -> Library.put(creds, r.target.toLong(), undoBody(r))
            Kind.LIBRARY_CREATED -> Library.undoCreated(ctx, creds, r.target.toLong())
            Kind.ACTIVITY_DELETED -> api.recreateActivity(r.before ?: throw IllegalStateException("Nothing saved to put back"))
            // joined laps: the interval list as it was goes back
            Kind.ACTIVITY_INTERVALS -> LapMerge.restore(creds, r)
            Kind.EVENT_DELETED -> if (r.target.toLongOrNull()?.let { IcuApi(creds).eventExists(it) } != true) {   // still there: the delete never went through
                val nid = IcuApi(creds).restoreEvent(r.before ?: throw IllegalStateException("Nothing saved to put back"))
                // the event is back under a new id: earlier records of it (an app-added double's EVENT_CREATED) follow it, so Undo all
                // still removes it and its tag still shows
                retarget(ctx, r.target, nid.toString(), r.id)
            }
            else -> {}
        }
        markUndone(ctx, setOf(r.id))
        runCatching { DayCache.forgetTotals(r.date) }   // that day's intervals.icu totals changed: fetched again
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

/**
 * The writers: each reads the previous values first, records its intent ([FixLog.Rec] with [FixLog.Rec.pending]), writes, then confirms
 * the record. A write that was refused removes its record; one whose outcome is unknown (the connection dropped) keeps it, so a kill or a
 * timeout in between never leaves an unlogged change.
 */
object FixWrite {
    internal fun previous(current: JSONObject, keys: Iterable<String>): JSONObject {
        val b = JSONObject()
        for (k in keys) b.put(k, if (current.has(k) && !current.isNull(k)) current.get(k) else JSONObject.NULL)
        return b
    }

    /** True when intervals.icu certainly did not apply the write (it answered with an error); a dropped connection is unknown. */
    fun refused(e: Throwable): Boolean =
        e is AuthException || e is RateLimitException || e is TooManyRequests || e is IllegalStateException ||
            (e is IOException && e.message?.contains("returned HTTP") == true)

    /** Records [rec] as pending, runs [write], then confirms it; see the class text. */
    internal fun <T> recorded(ctx: Context, rec: FixLog.Rec, log: Boolean = true, write: () -> T): T {
        if (!log) return write().also { runCatching { DayCache.forgetTotals(rec.date) } }
        val pending = FixLog.Rec(rec.id, rec.at, rec.date, rec.why, rec.kind, rec.target, rec.title, rec.before, rec.after, false, rec.batch, rec.note, pending = true)
        FixLog.addChecked(ctx, pending)
        val r = try { write().also { runCatching { DayCache.forgetTotals(rec.date) } } } catch (e: Throwable) {
            if (refused(e)) FixLog.remove(ctx, rec.id) else DebugLog.log(null, DebugLog.ERR, "fix log: outcome of the write to ${rec.target} unknown, record kept (${e.javaClass.simpleName})")
            throw e
        }
        FixLog.replace(ctx, rec)
        return r
    }

    /** [knownBefore] skips the read when the caller already has the previous values (bulk runs). */
    fun activity(ctx: Context, api: GymIcu, id: String, date: String, why: FixLog.Why, title: String, body: JSONObject,
                 batch: String? = null, knownBefore: JSONObject? = null, log: Boolean = true): FixLog.Rec {
        val keys = body.keys().asSequence().toList()
        val before = knownBefore ?: previous(api.getActivity(id), keys)
        val after = JSONObject(); for (k in keys) after.put(k, body.get(k))
        val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), date, why, FixLog.Kind.ACTIVITY, id, title, before, after, batch = batch)
        recorded(ctx, rec, log) { api.putActivity(id, body) }
        return rec
    }

    /** The fields of an activity kept so a removed one can be re-created ([GymIcu.recreateActivity]). */
    val ACTIVITY_KEEP = listOf("name", "type", "start_date_local", "moving_time", "elapsed_time", "icu_training_load", "description")

    /**
     * Removes an activity (only a Hevy placeholder next to a watch activity). Its fields are read and saved in the change log first; if they
     * can't be read nothing is deleted. Undo re-creates it as a manual activity with the same fields. A 404 (already gone) counts as done.
     */
    fun deleteActivity(ctx: Context, api: GymIcu, id: String, date: String, title: String) {
        val cur = api.getActivity(id)
        val before = previous(cur, ACTIVITY_KEEP)
        if (before.isNull("start_date_local")) throw IllegalStateException("Not deleted: the activity's start time could not be saved first")
        val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), date, FixLog.Why.DUPLICATE, FixLog.Kind.ACTIVITY_DELETED, id, title, before, null)
        recorded(ctx, rec) { api.deleteActivity(id) }
    }

    /**
     * [byYou]: an edit you typed in the editor, so the app's own rule (never change a run's step lengths) doesn't apply. Returns the record
     * it wrote, so callers attach Undo to exactly this change.
     */
    fun event(ctx: Context, api: GymIcu, id: Long, date: String, why: FixLog.Why, title: String, body: JSONObject, byYou: Boolean = false): FixLog.Rec {
        val keys = body.keys().asSequence().toList()
        val cur = api.getEvent(id)
        // standing rule: a rewritten description never changes the length of a scheduled run or its steps
        if (!byYou && body.has("description") && cur.optString("type").contains("Run", ignoreCase = true) &&
            !PowerBars.sameStepLengths(if (cur.isNull("description")) null else cur.optString("description"), body.optString("description")))
            throw IllegalStateException("Refused: this would change the length of the scheduled workout or its steps")
        val before = previous(cur, keys)
        val after = JSONObject(); for (k in keys) after.put(k, body.get(k))
        val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), date, why, FixLog.Kind.EVENT, id.toString(), title, before, after)
        recorded(ctx, rec) { api.putEvent(id, body) }
        return rec
    }
}
