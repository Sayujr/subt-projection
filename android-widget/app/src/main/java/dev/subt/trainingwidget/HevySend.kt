package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate

/**
 * Send to Hevy from the intervals.icu library: a library workout (or every workout in a folder) becomes a Hevy routine in the Hevy
 * routine folder of the same name (made when missing). The workout text is read into exercises ([HevySendText]) and each name matched
 * to Hevy's exercise templates ([HevyMatch]); your picks are remembered on the phone.
 *
 * Sending again updates the same routine (the id kept from the last send, else the same title in that folder when this app made it)
 * with a PUT, keeping the weights set in Hevy; the old routine is kept in Changes for Undo. Nothing in Hevy is ever deleted, and nothing is written to intervals.icu.
 */
object HevySend {
    /** One exercise line and the Hevy template it goes to ([id] null: no match yet). */
    class Row(val ex: HevySendText.Ex, var id: String?, var title: String?, val confident: Boolean) {
        var picked = false
        var leftOut = false
        val key: String get() = HevyMatch.key(ex.name)
        val ok: Boolean get() = !leftOut && id != null
        /** Needs a look: a guess that isn't sure, or nothing matched. */
        val unsure: Boolean get() = !leftOut && !picked && (id == null || !confident)
    }

    class Plan(val item: Library.Item, val rows: List<Row>, val existingId: String?)

    class Prep(val folder: String, val folderId: String?, val plans: List<Plan>, var templates: List<Pair<String, String>>)

    class Result(val created: Int, val updated: Int, val failed: List<Pair<String, String>>) {
        val sent get() = created + updated
    }

    private const val LEAVE_OUT = "-"

    private fun sp(ctx: Context) = ctx.getSharedPreferences("hevy_send", Context.MODE_PRIVATE)

    /** Your picks: [HevyMatch.key] of a name to a Hevy template id ("-": leave it out). */
    fun memory(ctx: Context): Map<String, String> = runCatching {
        val o = JSONObject(sp(ctx).getString("mem", null) ?: return emptyMap())
        o.keys().asSequence().associateWith { o.optString(it) }
    }.getOrDefault(emptyMap())

    fun remember(ctx: Context, name: String, templateId: String?) {
        val o = runCatching { JSONObject(sp(ctx).getString("mem", null) ?: "{}") }.getOrDefault(JSONObject())
        o.put(HevyMatch.key(name), templateId ?: LEAVE_OUT)
        sp(ctx).edit().putString("mem", o.toString()).apply()
    }

    private fun storedRoutine(ctx: Context, workoutId: Long): String? = sp(ctx).getString("r$workoutId", null)
    private fun storeRoutine(ctx: Context, workoutId: Long, routineId: String) { sp(ctx).edit().putString("r$workoutId", routineId).apply() }

    private fun JSONArray.objs(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
    private fun JSONObject.idOf(k: String): String? = if (has(k) && !isNull(k)) opt(k)?.toString()?.takeIf { it.isNotBlank() && it != "null" } else null

    /** The rows for one workout: remembered picks, else the best fuzzy match. */
    fun rows(text: String?, templates: List<Pair<String, String>>, memory: Map<String, String>): List<Row> =
        HevySendText.parse(text).map { ex ->
            val k = HevyMatch.key(ex.name)
            if (memory[k] == LEAVE_OUT) Row(ex, null, null, true).apply { leftOut = true; picked = true }
            else {
                val m = HevyMatch.best(ex.name, templates, memory)
                Row(ex, m.id, m.title, m.confident).apply { picked = m.remembered }
            }
        }

    /** Reads (only reads) Hevy's templates, folders and routines, and works out what each workout would become. */
    fun prepare(ctx: Context, key: String, folder: String, items: List<Library.Item>): Prep {
        val api = HevyApi(key)
        val templates = GymHevy.templates(ctx, api)
        if (templates.isEmpty()) throw IOException("Hevy sent no exercises")
        val folderId = api.routineFolders().objs().firstOrNull { it.optString("title").trim().equals(folder.trim(), true) }?.idOf("id")
        val routines = runCatching { api.routines().objs() }.getOrDefault(emptyList())
        val mem = memory(ctx)
        val plans = items.map { it ->
            val stored = storedRoutine(ctx, it.id)
            // a routine of the same title only counts when this app made it (its notes carry the "From intervals.icu ›" mark), so a
            // routine you made by hand in Hevy is never overwritten: a new one is made instead
            val sameTitle = folderId?.let { f -> routines.firstOrNull { r -> r.idOf("folder_id") == f && r.optString("title").trim().equals(it.name.trim(), true) && madeByApp(r) }?.idOf("id") }
            // the routine sent last time, unless the list shows it's gone (the list stops at 100 routines, so a missing one is checked again on send)
            val existing = stored?.takeIf { s -> routines.size >= 100 || routines.any { r -> r.idOf("id") == s } } ?: sameTitle
            Plan(it, rows(it.description, templates, mem), existing)
        }
        return Prep(folder, folderId, plans, templates)
    }

    /** Hevy's list again (after you add a custom exercise in Hevy). */
    fun refreshTemplates(ctx: Context, key: String): List<Pair<String, String>> = GymHevy.templates(ctx, HevyApi(key), fresh = true)

    /** The routine as Hevy's POST / PUT take it (without folder_id). Rounds are sets; a circuit is a superset. */
    fun body(title: String, notes: String, rows: List<Row>): JSONObject = JSONObject().put("title", title).put("notes", notes)
        .put("exercises", JSONArray().apply {
            for (r in rows.filter { it.ok }) put(JSONObject().put("exercise_template_id", r.id)
                .put("superset_id", r.ex.group ?: JSONObject.NULL)
                .put("rest_seconds", r.ex.rest).put("notes", r.ex.notes)
                .put("sets", JSONArray().apply {
                    repeat(r.ex.sets) {
                        put(JSONObject().put("type", "normal").put("weight_kg", JSONObject.NULL)
                            .put("reps", r.ex.reps ?: JSONObject.NULL).put("duration_seconds", r.ex.seconds ?: JSONObject.NULL)
                            .put("distance_meters", JSONObject.NULL).put("custom_metric", JSONObject.NULL))
                    }
                }))
        })

    /** The mark this app puts at the start of a sent routine's notes. */
    const val MARK = "From intervals.icu ›"

    /** True when a Hevy routine's notes carry [MARK], i.e. this app sent it. */
    fun madeByApp(routine: JSONObject): Boolean = !routine.isNull("notes") && routine.optString("notes").contains(MARK)

    /**
     * Keeps the weights you set in Hevy when a routine is sent again: each set in [after] takes `weight_kg` from the same set position
     * of the matching exercise in [current]. Exercises match by template id, the 1st of a template to the 1st, the 2nd to the 2nd, and so
     * on. Sets with no match stay empty (null). Returns a new object; [after] is not changed.
     */
    fun keepWeights(after: JSONObject, current: JSONObject): JSONObject {
        val out = JSONObject(after.toString())
        val curEx = current.optJSONArray("exercises")?.objs() ?: return out
        val byTemplate = curEx.groupBy { it.optString("exercise_template_id") }
        val seen = HashMap<String, Int>()
        val exs = out.optJSONArray("exercises") ?: return out
        for (e in exs.objs()) {
            val t = e.optString("exercise_template_id")
            val n = seen[t] ?: 0
            seen[t] = n + 1
            val match = byTemplate[t]?.getOrNull(n) ?: continue
            val curSets = match.optJSONArray("sets")?.objs() ?: continue
            val sets = e.optJSONArray("sets")?.objs() ?: continue
            for ((j, set) in sets.withIndex()) {
                val c = curSets.getOrNull(j) ?: break
                if (c.has("weight_kg") && !c.isNull("weight_kg")) {
                    val w = c.optDouble("weight_kg")
                    if (!w.isNaN()) set.put("weight_kg", w)
                }
            }
        }
        return out
    }

    private fun notFound(e: Throwable) = e is IOException && e.message?.contains("HTTP 404") == true

    /** Sends every plan (on your tap): makes the folder when missing, updates routines already there, creates the rest. Never deletes. */
    fun send(ctx: Context, key: String, prep: Prep): Result {
        PreviewAsk.check(ctx)
        val api = HevyApi(key)
        // look again just before making the folder, so two sends never make two folders
        val folderId = prep.folderId
            ?: api.routineFolders().objs().firstOrNull { it.optString("title").trim().equals(prep.folder.trim(), true) }?.idOf("id")
            ?: api.createFolder(prep.folder).also { FixLog.note(ctx, FixLog.Why.HEVY, "Hevy: made the routine folder ${prep.folder}") }
        var created = 0; var updated = 0
        val failed = ArrayList<Pair<String, String>>()
        for (p in prep.plans) {
            val name = p.item.name
            if (p.rows.none { it.ok }) { failed += name to "No exercises to send"; continue }
            val fresh = body(name, "$MARK ${prep.folder}", p.rows)
            try {
                var done = false
                val ex = p.existingId
                if (ex != null) {
                    val cur = try { api.routine(ex) } catch (e: Exception) { if (notFound(e)) null else throw e }
                    if (cur != null) {
                        val after = keepWeights(fresh, cur)
                        val before = GymLogSend.routineBody(cur.optString("title").ifBlank { name }, if (cur.isNull("notes")) "" else cur.optString("notes"), HevyLib.planOf(cur))
                        val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), LocalDate.now().toString(), FixLog.Why.HEVY, FixLog.Kind.HEVY_ROUTINE, ex,
                            "Hevy routine $name", JSONObject().put("routine", before), JSONObject().put("routine", after),
                            note = "updated Hevy routine $name from intervals.icu › ${prep.folder}")
                        FixWrite.recorded(ctx, rec) { api.putRoutineJson(ex, after) }
                        storeRoutine(ctx, p.item.id, ex)
                        updated++; done = true
                    }
                }
                if (!done) {
                    val body = JSONObject(fresh.toString()).put("folder_id", folderId.toLongOrNull() ?: folderId)
                    val id = api.postRoutineJson(body)
                    storeRoutine(ctx, p.item.id, id)
                    FixLog.note(ctx, FixLog.Why.HEVY, "Sent $name to Hevy › ${prep.folder} (new routine)")
                    created++
                }
                DebugLog.decision(ctx, "hevy send: library workout ${p.item.id} → routine (${if (done) "updated" else "new"}), ${p.rows.count { it.ok }} exercises (tap)")
            } catch (e: Exception) {
                ErrText.log("hevy send: $name", e)
                failed += name to HevySendText.errorText(e)
            }
        }
        return Result(created, updated, failed)
    }
}
