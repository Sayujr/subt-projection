package dev.subt.trainingwidget

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import java.net.URLEncoder
import java.time.Instant

/**
 * What happens after Finish in the gym logger, each part on its own (one failing never stops the others), each only after your tap and
 * recorded for Undo:
 *  - the routine changes you ticked go into the Hevy routine (the old routine is kept in the change log; Undo puts it back),
 *  - the workout goes to Hevy exactly as you did it (Hevy's API can't delete a workout, so that one is noted, not undoable here),
 *  - a WeightTraining activity with the per-second H10 heart rate goes to intervals.icu (a TCX upload), paired with the planned event;
 *    intervals.icu works out the load from the heart rate. Undo deletes that activity (only ever one this app uploaded).
 */
object GymLogSend {
    private fun JSONObject.strip(vararg k: String) = apply { k.forEach { remove(it) } }

    // ---------------------------------------------------------------- Hevy routine

    /** A routine in the form Hevy's PUT takes, from [plan]; set fields the logger doesn't edit (rep range…) are kept from Hevy's own JSON. */
    fun routineBody(title: String, notes: String, plan: List<PEx>): JSONObject = JSONObject().put("title", title).put("notes", notes)
        .put("exercises", JSONArray().apply {
            for (p in plan) put(JSONObject().put("exercise_template_id", p.templateId)
                .put("superset_id", p.supersetId?.toIntOrNull() ?: p.supersetId ?: JSONObject.NULL)
                .put("rest_seconds", p.rest).put("notes", p.notes)
                .put("sets", JSONArray().apply {
                    for (s in p.sets) {
                        val o = s.raw?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
                        o.strip("index", "rpe")
                        val oldReps = if (o.has("reps") && !o.isNull("reps")) o.optInt("reps") else null
                        o.put("type", s.type)
                        o.put("weight_kg", s.kg?.let { Math.round(it * 100) / 100.0 } ?: JSONObject.NULL)
                        o.put("reps", s.reps ?: JSONObject.NULL)
                        o.put("duration_seconds", s.secs ?: JSONObject.NULL)
                        if (!o.has("distance_meters")) o.put("distance_meters", JSONObject.NULL)
                        if (!o.has("custom_metric")) o.put("custom_metric", JSONObject.NULL)
                        // a rep range no longer matches reps you changed
                        if (oldReps != s.reps) o.remove("rep_range")
                        put(o)
                    }
                }))
        })

    /** Saves the ticked changes into the Hevy routine (the routine is read fresh first and kept for Undo). */
    fun saveRoutine(ctx: Context, st: LState, newPlan: List<PEx>, changeTexts: List<String>): FixLog.Rec {
        val id = st.routineId ?: throw IllegalStateException("This workout has no Hevy routine")
        val key = SecureKey.loadHevy(ctx) ?: throw IllegalStateException("Add your Hevy key first")
        val api = HevyApi(key)
        val cur = api.routine(id)
        val title = cur.optString("title").ifBlank { st.routineTitle }
        val notes = if (cur.isNull("notes")) "" else cur.optString("notes")
        val before = routineBody(title, notes, HevyLib.planOf(cur))
        val after = routineBody(title, notes, newPlan)
        val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), GymLogStore.dateOf(st.startMs), FixLog.Why.GYM_LOG, FixLog.Kind.HEVY_ROUTINE, id,
            "Hevy routine $title", JSONObject().put("routine", before), JSONObject().put("routine", after),
            note = "changed Hevy routine $title: " + changeTexts.joinToString("; "))
        FixWrite.recorded(ctx, rec) { api.putRoutineJson(id, after) }
        DebugLog.decision(ctx, "gym log: saved ${changeTexts.size} changes to Hevy routine $id (tap)")
        return rec
    }

    // ---------------------------------------------------------------- Hevy workout

    /** The workout exactly as done: exercises in the order you did them, only ticked sets, with weight, reps / time and RPE. */
    fun workoutBody(st: LState, endMs: Long): JSONObject {
        val order = st.order.mapNotNull { st.ex(it) } + st.exercises.filter { it.key !in st.order }
        return JSONObject().put("title", st.routineTitle.ifBlank { "Gym" }).put("description", "")
            .put("start_time", Instant.ofEpochMilli(st.startMs).toString()).put("end_time", Instant.ofEpochMilli(endMs).toString())
            .put("is_private", false)
            .put("exercises", JSONArray().apply {
                for (e in order) {
                    val done = e.sets.filter { it.done }
                    if (done.isEmpty() || e.templateId.isBlank()) continue
                    put(JSONObject().put("exercise_template_id", e.templateId).put("superset_id", e.supersetId?.toIntOrNull() ?: JSONObject.NULL).put("notes", e.notes)
                        .put("sets", JSONArray().apply {
                            for (s in done) put(JSONObject().put("type", s.type).apply {
                                s.kg?.let { put("weight_kg", Math.round(it * 100) / 100.0) }
                                if (e.timed) (s.secs ?: s.reps)?.let { put("duration_seconds", it) } else s.reps?.let { put("reps", it) }
                                if (!e.timed) s.secs?.let { put("duration_seconds", it) }
                                GymLogCalc.snapRpe(s.rpe)?.let { put("rpe", it) }
                            })
                        }))
                }
            })
    }

    fun postHevy(ctx: Context, st: LState): String {
        val key = SecureKey.loadHevy(ctx) ?: throw IllegalStateException("Add your Hevy key first")
        val end = st.endMs ?: System.currentTimeMillis()
        val id = HevyApi(key).postWorkoutJson(workoutBody(st, end))
        FixLog.add(ctx, FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), GymLogStore.dateOf(st.startMs), FixLog.Why.GYM_LOG, FixLog.Kind.NOTE, id,
            "Hevy workout ${st.routineTitle}", null, null,
            note = "logged ${st.routineTitle} in Hevy (${st.doneSets} sets). Hevy's API can't delete a workout: remove it in Hevy if you need to"))
        DebugLog.decision(ctx, "gym log: workout posted to Hevy as $id (tap)")
        return id
    }

    // ---------------------------------------------------------------- intervals.icu activity

    fun externalId(st: LState) = "training-today-gym-${st.startMs}"

    /** The activity name: "Gym · Upper A". */
    fun activityName(st: LState) = "Gym · " + GymLogCalc.titleFromEventName(st.routineTitle).ifBlank { "Workout" }

    private fun summary(st: LState): String = (st.order.mapNotNull { st.ex(it) } + st.exercises.filter { it.key !in st.order && it.doneCount > 0 })
        .filter { it.doneCount > 0 }
        .joinToString("\n") { e ->
            val sets = e.sets.filter { it.done }.map { PSet(it.type, it.kg, if (e.timed) null else it.reps, if (e.timed) it.secs ?: it.reps else it.secs) }
            "${e.title}: ${GymLogCalc.setsText(sets, e.timed)}"
        }

    /** POST /api/v1/athlete/{id}/activities as multipart (field "file" = the TCX, plus "name"); returns the new activity's id. */
    private fun upload(c: Credentials, name: String, description: String, externalId: String, fileName: String, data: ByteArray): String {
        val ath = URLEncoder.encode(c.athleteId, "UTF-8")
        val q = "name=" + URLEncoder.encode(name, "UTF-8") + "&external_id=" + URLEncoder.encode(externalId, "UTF-8") +
            "&description=" + URLEncoder.encode(description, "UTF-8")
        val boundary = "----tt" + System.currentTimeMillis()
        val conn = Net.open(URL("https://intervals.icu/api/v1/athlete/$ath/activities?$q"))
        try {
            val waited = IcuHttp.throttle.acquire()
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000; conn.readTimeout = 60_000
            conn.setRequestProperty("Authorization", "Basic " + Base64.encodeToString("API_KEY:${c.apiKey}".toByteArray(), Base64.NO_WRAP))
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            conn.doOutput = true
            conn.outputStream.use { out ->
                fun line(s: String) = out.write((s + "\r\n").toByteArray(Charsets.UTF_8))
                line("--$boundary"); line("Content-Disposition: form-data; name=\"name\""); line(""); line(name)
                line("--$boundary"); line("Content-Disposition: form-data; name=\"file\"; filename=\"$fileName\""); line("Content-Type: application/octet-stream"); line("")
                out.write(data); line("")
                line("--$boundary--")
            }
            val code = conn.responseCode
            DebugLog.net(conn, code, waited)
            if (code == 401 || code == 403) throw AuthException()
            if (code == 429) throw TooManyRequests(Pacing.parseRetryAfter(conn.getHeaderField("Retry-After")))
            if (code !in 200..299) {
                val err = runCatching { conn.errorStream?.bufferedReader()?.use { it.readText() }?.take(200) }.getOrNull().orEmpty()
                DebugLog.log(null, DebugLog.ERR, "intervals.icu upload failed: HTTP $code $err")
                throw IOException("intervals.icu returned HTTP $code")
            }
            val o = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val id = o.opt("id")?.toString()?.takeIf { it.isNotBlank() && it != "null" }
                ?: o.optJSONArray("activities")?.optJSONObject(0)?.opt("id")?.toString()?.takeIf { it.isNotBlank() && it != "null" }
            return id ?: throw IOException("intervals.icu took the file but returned no activity id")
        } finally { conn.disconnect() }
    }

    /** An activity of that day that already carries this workout's external id (an earlier upload whose answer never came). */
    private fun findUploaded(c: Credentials, st: LState): String? = runCatching {
        val d = java.time.LocalDate.parse(GymLogStore.dateOf(st.startMs))
        IcuApi(c).fetchActivitiesRaw(d, d).firstOrNull { it.optString("external_id") == externalId(st) }?.opt("id")?.toString()
    }.getOrNull()

    /**
     * Uploads the heart rate as a TCX file, then names it, makes it WeightTraining and pairs it with the planned event (when intervals.icu
     * didn't). Recorded as an app-created activity: Undo deletes it. [retry]: the last try's outcome was unknown, so look for it first.
     */
    fun uploadIcu(ctx: Context, st: LState, retry: Boolean): FixLog.Rec = IcuWriteLock.hold {
        if (PreviewStore.active(ctx)) throw IllegalStateException(PreviewStore.NOTHING_SAVED)
        val c = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        val end = st.endMs ?: System.currentTimeMillis()
        val secs = ((end - st.startMs) / 1000).toInt().coerceAtLeast(60)
        val name = activityName(st)
        val desc = summary(st)
        val id = (if (retry) findUploaded(c, st) else null)
            ?: upload(c, name, desc, externalId(st), "gym-${st.startMs}.tcx", GymTcx.build(st.startMs, secs, st.hr, desc).toByteArray(Charsets.UTF_8))
        val api = GymIcu(c)
        val fix = JSONObject().put("name", name).put("type", "WeightTraining").put("description", desc)
        runCatching { api.putActivity(id, fix) }.onFailure { DebugLog.error("gym log: naming activity $id failed", it) }
        var paired: Long? = null
        val ev = st.eventId
        if (ev != null) {
            val cur = runCatching { api.getActivity(id) }.getOrNull()
            val already = cur?.let { if (it.isNull("paired_event_id")) null else it.optLong("paired_event_id").takeIf { p -> p > 0 } }
            paired = already ?: if (runCatching { api.putActivity(id, JSONObject().put("paired_event_id", ev)) }
                    .onFailure { DebugLog.error("gym log: pairing $id with event $ev failed", it) }.isSuccess) ev else null
        }
        val after = JSONObject().put("name", name).put("type", "WeightTraining").put("moving_time", secs)
        if (paired != null) after.put("paired_event_id", paired)
        val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), GymLogStore.dateOf(st.startMs), FixLog.Why.GYM_LOG, FixLog.Kind.ACTIVITY_CREATED, id, name,
            null, after, note = "uploaded from the gym logger with ${st.hr.count { it > 0 }} s of heart rate")
        FixLog.add(ctx, rec)
        DebugLog.decision(ctx, "gym log: uploaded $id ($secs s, ${st.hr.count { it > 0 }} s heart rate), paired=${paired != null} (tap)")
        rec
    }

    /** intervals.icu's load for the uploaded activity, once it has worked it out (null until then). */
    fun loadOf(ctx: Context, activityId: String): Int? {
        val c = Prefs.credentials(ctx) ?: return null
        val a = runCatching { GymIcu(c).getActivity(activityId) }.getOrNull() ?: return null
        return if (a.isNull("icu_training_load")) null else a.optDouble("icu_training_load").takeIf { !it.isNaN() && it > 0 }?.let { Math.round(it).toInt() }
    }
}
