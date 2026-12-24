package dev.subt.trainingwidget

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.max

/** What the Gym section keeps on the phone: caches of intervals.icu and Hevy, settings, the change history and the Undo stack. */
object GymStore {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE)
    private fun file(ctx: Context, name: String) = File(ctx.filesDir, name)

    // ---- Hevy cache
    /** [fullAt]: when every page was last read (now, unless only the first page was checked against the cache). */
    fun saveHevy(ctx: Context, workouts: JSONArray, fullAt: Long = System.currentTimeMillis()) = runCatching {
        file(ctx, "gym_hevy.json").writeText(JSONObject().put("at", System.currentTimeMillis()).put("full", fullAt).put("workouts", workouts).toString())
    }

    private fun hevyRaw(ctx: Context): JSONObject? = runCatching { JSONObject(file(ctx, "gym_hevy.json").readText()) }.getOrNull()
    /** The cached workouts as Hevy sent them (newest first), or null when nothing is cached. */
    fun hevyRawWorkouts(ctx: Context): JSONArray? = hevyRaw(ctx)?.optJSONArray("workouts")
    /** When every page of Hevy's workouts was last read (a cache from before this was kept: its own time). */
    fun hevyFullAt(ctx: Context): Long = hevyRaw(ctx)?.let { it.optLong("full", it.optLong("at")) } ?: 0L
    fun hevyWorkouts(ctx: Context): List<HevyWorkout> = HevyParse.workouts(hevyRaw(ctx)?.optJSONArray("workouts"))
    fun hevyAt(ctx: Context): Long = hevyRaw(ctx)?.optLong("at") ?: 0L

    fun saveRoutines(ctx: Context, routines: JSONArray) = runCatching { file(ctx, "gym_routines_cache.json").writeText(routines.toString()) }
    fun routinesCache(ctx: Context): JSONArray = runCatching { JSONArray(file(ctx, "gym_routines_cache.json").readText()) }.getOrDefault(JSONArray())

    // ---- intervals.icu cache (runs, gym events, gym activities)
    fun saveItems(ctx: Context, list: List<Workout>) = runCatching {
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().put("n", it.name).put("t", it.type).put("s", it.seconds).put("l", it.load).put("m", it.distanceM).put("st", it.status.name)
                .put("d", it.date).put("pl", it.plannedLoad).putOpt("id", it.activityId).putOpt("ei", it.eventId).putOpt("sl", it.startLocal).put("hd", it.hasDescription))
        }
        file(ctx, "gym_icu.json").writeText(JSONObject().put("at", System.currentTimeMillis()).put("items", a).toString())
    }

    private fun itemsRaw(ctx: Context): JSONObject? = runCatching { JSONObject(file(ctx, "gym_icu.json").readText()) }.getOrNull()
    fun itemsAt(ctx: Context): Long = itemsRaw(ctx)?.optLong("at") ?: 0L
    fun items(ctx: Context): List<Workout> {
        val a = itemsRaw(ctx)?.optJSONArray("items") ?: return emptyList()
        return GymLink.fillStravaFromHevy(GymLink.hideStravaStubs((0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { x ->
            Workout(x.optString("n"), x.optString("t"), x.optInt("s"), x.optInt("l"), x.optDouble("m", 0.0), runCatching { WorkoutStatus.valueOf(x.optString("st")) }.getOrDefault(WorkoutStatus.PLANNED),
                x.optString("d"), x.optInt("pl"), null, x.optString("id").ifBlank { null }, x.optLong("ei", 0L).takeIf { it > 0 }, x.optString("sl").ifBlank { null }, x.optBoolean("hd", false))
        }), hevyCached(ctx))
    }

    @Volatile private var hevyMemo: Pair<Long, List<HevyWorkout>>? = null
    /** The cached Hevy workouts, parsed once per download. */
    fun hevyCached(ctx: Context): List<HevyWorkout> {
        val at = file(ctx, "gym_hevy.json").lastModified()
        hevyMemo?.let { if (it.first == at) return it.second }
        return runCatching { hevyWorkouts(ctx) }.getOrDefault(emptyList()).also { hevyMemo = at to it }
    }

    // ---- muscle groups (Hevy template primary muscle, cached a week) and the weekly aims
    fun saveMuscles(ctx: Context, m: Map<String, String>) = runCatching {
        file(ctx, "gym_muscles.json").writeText(JSONObject().put("at", System.currentTimeMillis()).put("m", JSONObject(m)).toString())
    }
    private fun musclesRaw(ctx: Context): JSONObject? = runCatching { JSONObject(file(ctx, "gym_muscles.json").readText()) }.getOrNull()
    fun musclesAt(ctx: Context): Long = musclesRaw(ctx)?.optLong("at") ?: 0L
    fun muscles(ctx: Context): Map<String, String> {
        val o = musclesRaw(ctx)?.optJSONObject("m") ?: return emptyMap()
        return o.keys().asSequence().associateWith { o.optString(it) }
    }
    fun muscleAim(ctx: Context, g: GymOverload.Group): Int = sp(ctx).getInt("gym_aim_${g.name}", g.aim)
    fun setMuscleAim(ctx: Context, g: GymOverload.Group, v: Int) = sp(ctx).edit().putInt("gym_aim_${g.name}", v.coerceIn(0, 40)).apply()
    fun muscleAims(ctx: Context): Map<GymOverload.Group, Int> = GymOverload.Group.entries.associateWith { muscleAim(ctx, it) }

    // ---- settings
    /** The chosen gym's slot id ([GymHours.GYM_1] / [GymHours.GYM_2]); its name is [defaultGymName]. */
    fun defaultGym(ctx: Context): String {
        GymHours.Store.migrate(ctx)
        return sp(ctx).getString("gym_default_slot", null)?.takeIf { it in GymHours.GYMS } ?: GymHours.GYM_1
    }
    fun setDefaultGym(ctx: Context, slot: String) = sp(ctx).edit().putString("gym_default_slot", slot).apply()
    /** The chosen gym's name, as you set it in Settings → Gym → Gyms. */
    fun defaultGymName(ctx: Context): String = GymHours.Store.name(ctx, defaultGym(ctx))

    /** Routine title → Hevy routine id, for the routines this app created (the only ones it ever updates). */
    fun routineIds(ctx: Context): Map<String, String> = runCatching {
        val o = JSONObject(sp(ctx).getString("gym_routine_ids", "{}") ?: "{}")
        o.keys().asSequence().associateWith { o.getString(it) }
    }.getOrDefault(emptyMap())

    fun saveRoutineIds(ctx: Context, m: Map<String, String>) {
        val o = JSONObject(); m.forEach { (k, v) -> o.put(k, v) }
        sp(ctx).edit().putString("gym_routine_ids", o.toString()).apply()
    }

    fun folderId(ctx: Context): String? = sp(ctx).getString("gym_folder_id", null)
    fun setFolderId(ctx: Context, id: String) = sp(ctx).edit().putString("gym_folder_id", id).apply()

    fun tm(ctx: Context, l: Gym.Lift): Gym.TmState? = runCatching {
        val o = JSONObject(sp(ctx).getString("gym_tm_${l.name}", null) ?: return null)
        Gym.TmState(o.getDouble("tm"), o.getString("asOf"), o.getDouble("best"), o.getInt("times"))
    }.getOrNull()

    fun saveTm(ctx: Context, l: Gym.Lift, s: Gym.TmState) =
        sp(ctx).edit().putString("gym_tm_${l.name}", JSONObject().put("tm", s.tm).put("asOf", s.asOf).put("best", s.best).put("times", s.times).toString()).apply()

    fun isDone(ctx: Context, d: LocalDate) = sp(ctx).getBoolean("gym_done_$d", false)
    fun setDone(ctx: Context, d: LocalDate) = sp(ctx).edit().putBoolean("gym_done_$d", true).apply()

    fun avoid(ctx: Context, d: LocalDate): Set<Gym.Body> =
        (sp(ctx).getString("gym_avoid_$d", "") ?: "").split(",").mapNotNull { n -> Gym.Body.entries.firstOrNull { it.name == n } }.toSet()

    fun setAvoid(ctx: Context, d: LocalDate, s: Set<Gym.Body>) = sp(ctx).edit().putString("gym_avoid_$d", s.joinToString(",") { it.name }).apply()

    /** Activities whose load was already copied from the plan (so a failed or repeated pass never writes twice). */
    /** The training max each lift's upcoming event description was last written for. */
    fun descTm(ctx: Context, l: Gym.Lift): Double? = sp(ctx).getString("gym_desc_tm_${l.name}", null)?.toDoubleOrNull()
    fun setDescTm(ctx: Context, l: Gym.Lift, tm: Double) = sp(ctx).edit().putString("gym_desc_tm_${l.name}", tm.toString()).apply()

    /** The compound weight the plan had for a lift's session on [d] (saved when that session advanced the training max). */
    fun plannedWeight(ctx: Context, d: LocalDate, l: Gym.Lift): Double? = sp(ctx).getString("gym_pw_${l.name}_$d", null)?.substringBefore("|")?.toDoubleOrNull()
    /** Planned sets and reps saved with the weight, or null. */
    fun plannedSetsReps(ctx: Context, d: LocalDate, l: Gym.Lift): Pair<Int, Int>? = runCatching {
        val p = (sp(ctx).getString("gym_pw_${l.name}_$d", null) ?: return null).split("|")
        p[1].toInt() to p[2].toInt()
    }.getOrNull()
    fun setPlannedWeight(ctx: Context, d: LocalDate, l: Gym.Lift, p: Gym.WorkPlan) =
        sp(ctx).edit().putString("gym_pw_${l.name}_$d", "${p.weight}|${p.sets}|${p.reps}").apply()

    /** The lighter gym week the user applied: first and last day (or null). */
    fun lightWeek(ctx: Context): Pair<LocalDate, LocalDate>? = runCatching {
        val a = sp(ctx).getString("gym_light_week", null) ?: return null
        LocalDate.parse(a.substringBefore("|")) to LocalDate.parse(a.substringAfter("|"))
    }.getOrNull()
    fun setLightWeek(ctx: Context, from: LocalDate?, to: LocalDate?) =
        sp(ctx).edit().apply { if (from == null || to == null) remove("gym_light_week") else putString("gym_light_week", "$from|$to") }.apply()
    fun dismissed(ctx: Context, key: String): Boolean = sp(ctx).getBoolean("gym_dismiss_$key", false)
    fun dismiss(ctx: Context, key: String) = sp(ctx).edit().putBoolean("gym_dismiss_$key", true).apply()

    fun flag(ctx: Context, k: String): Boolean = sp(ctx).getBoolean(k, false)
    fun setFlag(ctx: Context, k: String) = sp(ctx).edit().putBoolean(k, true).apply()

    fun copied(ctx: Context): Set<String> = (sp(ctx).getString("gym_copied", "") ?: "").split(",").filter { it.isNotBlank() }.toSet()
    fun addCopied(ctx: Context, id: String, sync: Boolean = false) {
        val e = sp(ctx).edit().putString("gym_copied", (copied(ctx) + id).toList().takeLast(1500).joinToString(","))
        if (sync) e.commit() else e.apply()
    }
    fun removeCopied(ctx: Context, id: String) { sp(ctx).edit().putString("gym_copied", (copied(ctx) - id).toList().joinToString(",")).commit() }

    // ---- change history ("what the app changed in intervals.icu / Hevy")
    /** The newest [n] lines of the "Fixed by Training Today" list (see [FixLog]), oldest first. */
    fun history(ctx: Context, n: Int = 60): List<String> = FixLog.all(ctx).takeLast(n).map { FixLog.line(it) }
    /** A plain note in the change list (no intervals.icu write to undo, e.g. Hevy routines). Writes to intervals.icu go through [FixWrite]. */
    fun addHistory(ctx: Context, line: String) = FixLog.note(ctx, FixLog.Why.HEVY, line)

    // ---- Undo stack
    class Undo(val label: String, val at: String, val renames: List<Rename>, val created: List<Long>) {
        class Rename(val id: Long, val name: String, val desc: String, val load: Int?)
        fun toJson(): JSONObject = JSONObject().put("label", label).put("at", at)
            .put("renames", JSONArray().apply { renames.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("desc", it.desc).putOpt("load", it.load)) } })
            .put("created", JSONArray().apply { created.forEach { put(it) } })

        companion object {
            fun fromJson(o: JSONObject): Undo {
                val r = o.optJSONArray("renames") ?: JSONArray(); val c = o.optJSONArray("created") ?: JSONArray()
                return Undo(o.optString("label"), o.optString("at"),
                    (0 until r.length()).map { val x = r.getJSONObject(it); Rename(x.getLong("id"), x.optString("name"), x.optString("desc"), if (x.has("load") && !x.isNull("load")) x.getInt("load") else null) },
                    (0 until c.length()).map { c.getLong(it) })
            }
        }
    }

    fun undoStack(ctx: Context): List<Undo> = runCatching {
        val a = JSONArray(sp(ctx).getString("gym_undo", "[]") ?: "[]")
        (0 until a.length()).map { Undo.fromJson(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun saveUndoStack(ctx: Context, l: List<Undo>) =
        sp(ctx).edit().putString("gym_undo", JSONArray().apply { l.takeLast(15).forEach { put(it.toJson()) } }.toString()).apply()
}

/** intervals.icu calls the Gym section needs beyond IcuApi (events: read one, edit one, add one; an activity's load and heart rate). */
/** Counts the writes (POST/PUT/DELETE) made to intervals.icu through [GymIcu], so a run can tell whether it changed anything. */
object WriteTally {
    private val n = java.util.concurrent.atomic.AtomicLong()
    fun note() { n.incrementAndGet() }
    fun mark(): Long = n.get()
    /** True when anything was written since [mark] (a value from [mark]). */
    fun wroteSince(mark: Long): Boolean = wrote(mark, n.get())
    fun wrote(before: Long, after: Long): Boolean = after != before
}

class GymIcu(private val creds: Credentials) {
    private val ath get() = URLEncoder.encode(creds.athleteId, "UTF-8")

    private fun call(method: String, path: String, body: JSONObject? = null): String =
        IcuHttp.request(creds, method, path, body).also { if (method != "GET") WriteTally.note() }

    fun getEvent(id: Long): JSONObject = JSONObject(call("GET", "/athlete/$ath/events/$id"))

    /** Changes only the name, description and planned load of an event (date and time stay). */
    fun editEvent(id: Long, name: String, description: String, load: Int?) {
        val b = JSONObject().put("name", name).put("description", description)
        if (load != null) b.put("icu_training_load", load)
        call("PUT", "/athlete/$ath/events/$id", b)
    }

    fun createGymEvent(date: String, startMin: Int, name: String, description: String, load: Int): Long {
        val start = String.format(java.util.Locale.US, "%sT%02d:%02d:00", date, startMin / 60, startMin % 60)
        val b = JSONObject().put("category", "WORKOUT").put("type", "WeightTraining").put("start_date_local", start)
            .put("name", name).put("moving_time", 1500).put("description", description).put("icu_training_load", load)
        return JSONObject(call("POST", "/athlete/$ath/events", b)).getLong("id")
    }

    /**
     * Creates a manual activity (POST /athlete/{id}/activities/manual) for a gym session that only exists as a read-only Strava
     * activity. Returns the new activity's id.
     */
    fun createManualActivity(m: GymLink.Manual): String {
        val b = JSONObject().put("name", m.name).put("type", "WeightTraining").put("start_date_local", m.startLocal)
            .put("moving_time", m.seconds).put("elapsed_time", m.seconds).put("icu_training_load", m.load).put("description", m.description)
        val r = JSONObject(call("POST", "/athlete/$ath/activities/manual", b))
        val id = r.opt("id")?.toString().orEmpty()
        if (id.isBlank()) throw IOException("intervals.icu created the activity but returned no id")
        return id
    }

    /**
     * A manual Walk activity (travel mode's walk from steps, see [ProxyWalk]): its time and its load as given (never more than the step count
     * supports). Only after your tap, or in travel mode after 21:00 with an Undo card; logged in the change log. Returns the new id.
     */
    fun createManualWalk(name: String, startLocal: String, seconds: Int, load: Int, description: String): String {
        val b = JSONObject().put("name", name).put("type", "Walk").put("start_date_local", startLocal)
            .put("moving_time", seconds).put("elapsed_time", seconds).put("icu_training_load", load).put("description", description)
        val r = JSONObject(call("POST", "/athlete/$ath/activities/manual", b))
        val id = r.opt("id")?.toString().orEmpty()
        if (id.isBlank()) throw IOException("intervals.icu created the activity but returned no id")
        return id
    }

    fun getActivity(id: String): JSONObject = JSONObject(call("GET", "/activity/" + URLEncoder.encode(id, "UTF-8")))

    /** Writes the given fields (JSON nulls allowed) onto a completed activity. */
    fun putActivity(id: String, body: JSONObject) { call("PUT", "/activity/" + URLEncoder.encode(id, "UTF-8"), body) }

    /** Deletes a completed activity (404: already gone, which counts as done). Only the Hevy placeholder when a Garmin gym activity exists the same day; logged and undoable. */
    fun deleteActivity(id: String) { IcuHttp.request(creds, "DELETE", "/activity/" + URLEncoder.encode(id, "UTF-8"), okOn404 = true) }

    /**
     * Puts a removed activity back as a manual activity with the fields saved before it was deleted (name, type, start_date_local,
     * moving_time, icu_training_load, description). It is a new activity (new id; a manual one has no Hevy source link), which is why the
     * automatic Hevy-placeholder removal leaves that day alone afterwards ([FixLog.undoneDeleteDates]). Returns the new id.
     */
    fun recreateActivity(saved: JSONObject): String {
        val b = JSONObject()
        b.put("name", saved.optString("name").ifBlank { "Workout" })
        b.put("type", saved.optString("type").ifBlank { "Other" })
        b.put("start_date_local", saved.getString("start_date_local"))
        val secs = saved.optInt("moving_time", 0)
        b.put("moving_time", secs); b.put("elapsed_time", saved.optInt("elapsed_time", secs).takeIf { it > 0 } ?: secs)
        if (saved.has("icu_training_load") && !saved.isNull("icu_training_load")) b.put("icu_training_load", saved.get("icu_training_load"))
        if (saved.has("description") && !saved.isNull("description")) b.put("description", saved.getString("description"))
        val r = JSONObject(call("POST", "/athlete/$ath/activities/manual", b))
        val id = r.opt("id")?.toString().orEmpty()
        if (id.isBlank()) throw IOException("intervals.icu created the activity but returned no id")
        return id
    }

    /** Writes the given fields onto a planned event. */
    fun putEvent(id: Long, body: JSONObject) { call("PUT", "/athlete/$ath/events/$id", body) }

    /** Sets a completed activity's training load (used only to copy the planned load onto a gym session that has none). */
    fun setActivityLoad(activityId: String, load: Int) {
        call("PUT", "/activity/" + URLEncoder.encode(activityId, "UTF-8"), JSONObject().put("icu_training_load", load))
    }

    /** Writes name / type / duration / load / description / pairing onto a completed activity (only the fields given). */
    fun updateActivity(f: GymLink.Fix) {
        val b = JSONObject()
        f.name?.let { b.put("name", it) }
        f.type?.let { b.put("type", it) }
        f.seconds?.let { b.put("moving_time", it); b.put("elapsed_time", it) }
        f.load?.let { b.put("icu_training_load", it) }
        f.description?.let { b.put("description", it) }
        f.pairEventId?.let { b.put("paired_event_id", it) }
        call("PUT", "/activity/" + URLEncoder.encode(f.activityId, "UTF-8"), b)
    }

    /** The activity's heart-rate stream (one value per second), or empty. */
    fun heartRate(activityId: String): List<Int> = runCatching {
        // Strava-imported activities (numeric ids) can't be read through the API (HTTP 422): not asked
        if (GymLink.isStravaId(activityId)) return@runCatching emptyList<Int>()
        val a = JSONArray(call("GET", "/activity/" + URLEncoder.encode(activityId, "UTF-8") + "/streams?types=heartrate"))
        for (i in 0 until a.length()) {
            val s = a.optJSONObject(i) ?: continue
            if (s.optString("type") == "heartrate") {
                val d = s.optJSONArray("data") ?: continue
                return@runCatching (0 until d.length()).map { d.optInt(it) }
            }
        }
        emptyList<Int>()
    }.getOrDefault(emptyList())
}

/** Everything the screens need about the plan, built from the caches (no network). */
object GymPlan {
    private val ZONE get() = ZoneId.systemDefault()
    const val PAST_DAYS = 120L
    const val AHEAD_DAYS = 190L

    fun isGym(w: Workout) = w.type.contains("Weight", ignoreCase = true) || Gym.isGymEventName(w.name) || Regex("^gym", RegexOption.IGNORE_CASE).containsMatchIn(w.name)

    fun runKind(w: Workout): Gym.RunKind = when {
        w.status == WorkoutStatus.RACE -> Gym.RunKind.RACE
        else -> when (Weather.typeOf(w)) {
            Weather.RunType.TT -> Gym.RunKind.TT
            Weather.RunType.SUBT -> Gym.RunKind.SUBT
            Weather.RunType.LONG -> Gym.RunKind.LONG
            Weather.RunType.EASY -> Gym.RunKind.EASY
        }
    }

    class Targets(
        val tm: Map<Gym.Lift, Gym.TmState>, val e1rm: Map<Gym.Lift, Double>, val best: Map<Gym.Lift, Double>,
        val notes: Map<Gym.Lift, String>, val isoLb: List<Double>, val fromHevy: Boolean,
    )

    /** One work-set's best e1RM across a lift's logged exercises. */
    private fun bestE1rm(sets: List<Gym.SetLog>): Double? = GymRules.split(sets, true).work.mapNotNull { Gym.e1rm(it.weightLb, it.reps, GymRules.logged(it)) }.maxOrNull()

    /** Training maxes (advanced by every session logged since last time), current / best e1RM and the iso weights. [persist] saves the TM state. */
    fun targets(ctx: Context, hevy: List<HevyWorkout>, today: LocalDate, persist: Boolean = true): Targets {
        val ref = mapOf(Gym.Lift.SQUAT to 174.0, Gym.Lift.DEADLIFT to 208.0, Gym.Lift.BENCH to 143.0, Gym.Lift.PRESS to 96.0)
        val tm = HashMap<Gym.Lift, Gym.TmState>(); val e1 = HashMap<Gym.Lift, Double>(); val best = HashMap<Gym.Lift, Double>(); val notes = HashMap<Gym.Lift, String>()
        for (l in Gym.Lift.entries) {
            val sessions = hevy.mapNotNull { w ->
                val d = w.date(ZONE) ?: return@mapNotNull null
                val ex = w.exercises.firstOrNull { Gym.liftOfExercise(it.title) == l } ?: return@mapNotNull null
                d to ex.logs
            }.sortedBy { it.first }
            if (sessions.isEmpty()) {
                val r = ref.getValue(l)
                tm[l] = Gym.TmState(Gym.initialTm(r), "", r, 0); e1[l] = r; best[l] = r
                continue
            }
            val bestAll = sessions.mapNotNull { bestE1rm(it.second) }.maxOrNull() ?: ref.getValue(l)
            val recent = sessions.filter { ChronoUnit.DAYS.between(it.first, today) <= 84 }.mapNotNull { bestE1rm(it.second) }.maxOrNull() ?: bestAll
            var st = GymStore.tm(ctx, l) ?: Gym.TmState(Gym.initialTm(recent), sessions.last().first.toString(), bestAll, sessions.size)
            for ((d, logs) in sessions) if (d.toString() > st.asOf) {
                if (persist) GymStore.setPlannedWeight(ctx, d, l, Gym.workPlan(st.tm, st.times))
                val (n, note) = Gym.advance(st, d.toString(), logs, l)
                st = n; if (note != null) notes[l] = note
            }
            st = Gym.TmState(st.tm, st.asOf, max(st.best, bestAll), st.times)
            if (persist) GymStore.saveTm(ctx, l, st)
            tm[l] = st; best[l] = st.best
            e1[l] = bestE1rm(sessions.last().second) ?: recent
        }
        val iso = Gym.ISO_SLOTS.map { slot ->
            var found: Double? = null
            for (w in hevy.sortedByDescending { it.start }) {
                val ex = w.exercises.firstOrNull { e -> slot.keys.any { e.title.lowercase().contains(it) } } ?: continue
                found = exerciseTarget(hevy, ex.title, null, e1).weight.takeIf { t -> t > 0 }
                if (found != null) break
            }
            found ?: slot.defaultLb
        }
        return Targets(tm, e1, best, notes, iso, hevy.isNotEmpty())
    }

    /** Logged sets of [title] on days before [before] (all days when null), oldest first, one list per day. */
    private fun history(hevy: List<HevyWorkout>, title: String, before: LocalDate?): List<List<Gym.SetLog>> {
        val key = title.lowercase()
        return hevy.filter { w -> before == null || w.date(ZONE)?.isBefore(before) == true }.sortedBy { it.start }
            .mapNotNull { w -> w.exercises.filter { it.title.lowercase() == key }.takeIf { it.isNotEmpty() }?.flatMap { it.logs } }
    }

    /**
     * The weight target for [title] as it stood before the session on [before] (null: now): from its own history by the progression rules,
     * else estimated from the closest similar exercise or your e1RM (then [GymRules.ExTarget.estimated] is true).
     */
    fun exerciseTarget(hevy: List<HevyWorkout>, title: String, before: LocalDate?, e1rm: Map<Gym.Lift, Double>): GymRules.ExTarget {
        GymRules.targetFor(title, history(hevy, title, before))?.let { return it }
        val known = HashMap<String, GymRules.ExTarget>()
        for (t in hevy.flatMap { w -> w.exercises.map { it.title } }.distinct()) {
            if (t.equals(title, true) || GymRules.kindOf(t) == GymRules.ExKind.COMPOUND) continue
            GymRules.targetFor(t, history(hevy, t, before))?.let { known[t] = it }
        }
        return GymRules.estimate(title, known, e1rm)
    }

    /** Inputs for [GymDeload] from the caches: Hevy compound sessions, wellness days, weekly loads, races and time trials. */
    fun deloadInput(ctx: Context, b: Built): GymDeload.Input {
        val sessions = b.hevy.mapNotNull { w ->
            val d = w.date(ZONE) ?: return@mapNotNull null
            val ex = w.exercises.firstOrNull { Gym.liftOfExercise(it.title) != null } ?: return@mapNotNull null
            val l = Gym.liftOfExercise(ex.title)!!
            val cls = GymRules.classify(ex.logs, true)
            val work = cls.filter { it.role == GymRules.Role.WORK }.map { it.set }
            if (work.isEmpty()) return@mapNotNull null
            // planned reps missed: every planned set was attempted at the planned weight and a rep was short
            val pw = GymStore.plannedWeight(ctx, d, l)
            val sr = GymStore.plannedSetsReps(ctx, d, l)
            val missed = if (pw == null || sr == null) false else {
                val atPlan = cls.filter { it.role == GymRules.Role.WORK && !it.top && it.set.weightLb >= pw - 0.5 }.map { it.set }
                atPlan.size >= sr.first && atPlan.any { it.reps < sr.second }
            }
            GymDeload.LiftSession(d, l, work, missed)
        }
        val snap = Prefs.snapshot(ctx)
        fun weekLoad(mon: LocalDate, actual: Boolean): Double = b.items.filter { it.date >= mon.toString() && it.date <= mon.plusDays(6).toString() }
            .sumOf { if (actual) (if (it.status == WorkoutStatus.DONE) it.load else 0) else maxOf(it.load, it.plannedLoad) }.toDouble()
        val thisMon = Gym.weekStart(b.today)
        val last = (4 downTo 1).map { weekLoad(thisMon.minusWeeks(it.toLong()), true) }
        // this week and the next three: the lighter week can be up to two weeks out, and the week before it counts too
        val planned = (0..3).associate { k -> thisMon.plusWeeks(k.toLong()) to weekLoad(thisMon.plusWeeks(k.toLong()), false) }
        val races = snap?.races.orEmpty().mapNotNull { r -> runCatching { LocalDate.parse(r.date) }.getOrNull()?.let { it to r.category } }
        val tts = b.items.filter { it.status == WorkoutStatus.PLANNED && it.type.contains("Run", true) && it.date >= b.today.toString() && runKind(it) == Gym.RunKind.TT }
            .mapNotNull { runCatching { LocalDate.parse(it.date) }.getOrNull() }.distinct()
        return GymDeload.Input(b.today, sessions, snap?.days.orEmpty(), last, planned, races, tts)
    }

    class Built(
        val today: LocalDate, val days: List<Gym.DayIn>, val sessions: Map<LocalDate, Gym.Session>, val items: List<Workout>,
        val hevy: List<HevyWorkout>, val targets: Targets, val logged: Set<LocalDate>, val converted: Boolean,
    ) {
        val byDate = days.associateBy { it.date }
        fun gymItems(d: LocalDate) = items.filter { it.date == d.toString() && isGym(it) }
        fun plannedGym(d: LocalDate) = gymItems(d).filter { it.status == WorkoutStatus.PLANNED && it.eventId != null }.let { l -> l.firstOrNull { Gym.liftOfEventName(it.name) != null } ?: l.firstOrNull() }
        fun doneGym(d: LocalDate) = gymItems(d).firstOrNull { it.status == WorkoutStatus.DONE }
        fun runs(d: LocalDate) = items.filter { it.date == d.toString() && it.type.contains("Run", true) }
        fun hevyOn(d: LocalDate): HevyWorkout? = hevy.filter { it.date(ZONE) == d }.maxByOrNull { it.exercises.size }
        fun session(d: LocalDate): Gym.Session? = sessions[d]
    }

    fun build(ctx: Context, today: LocalDate = LocalDate.now()): Built {
        val items = GymStore.items(ctx)
        val hevy = GymStore.hevyWorkouts(ctx)
        val targets = targets(ctx, hevy, today)
        val from = today.minusDays(14)
        val to = today.plusDays(AHEAD_DAYS)
        val days = ArrayList<Gym.DayIn>()
        var d = from
        while (!d.isAfter(to)) {
            val ds = d.toString()
            val runs = items.filter { it.date == ds && it.type.contains("Run", true) }
            val kind = when {
                runs.any { it.status == WorkoutStatus.RACE } -> Gym.RunKind.RACE
                runs.isEmpty() -> Gym.RunKind.NONE
                else -> runKind(runs.maxByOrNull { it.seconds }!!)
            }
            days += Gym.DayIn(d, kind, items.any { it.date == ds && isGym(it) })
            d = d.plusDays(1)
        }
        // Compounds are re-planned every day from the last DONE one (Hevy, or a finished calendar event) plus the run calendar. Planned
        // compound events in the calendar are not fixed: they only suggest the lift for a day the planner picks anyway.
        val fixed = LinkedHashMap<LocalDate, Gym.Lift>()
        val prefer = HashMap<LocalDate, Gym.Lift>()
        for (w in items) if (isGym(w)) Gym.liftOfEventName(w.name)?.let { l ->
            runCatching { LocalDate.parse(w.date) }.getOrNull()?.let { d -> if (w.status == WorkoutStatus.DONE) fixed[d] = l else if (!d.isBefore(today)) prefer[d] = l }
        }
        val history = HashMap<Gym.Lift, Int>()
        for (w in hevy) {
            val l = w.lift ?: continue
            val wd = w.date(ZONE) ?: continue
            val ago = ChronoUnit.DAYS.between(wd, today)
            if (ago in 0..60) { if (wd !in fixed) fixed[wd] = l } else if (ago in 61..180) history[l] = (history[l] ?: 0) + 1
        }
        val blocked = HashSet<LocalDate>()
        if (hevy.any { it.lift == null && it.date(ZONE) == today }) blocked += today
        val planned = Gym.planSessions(days, fixed.filterKeys { !it.isAfter(today) }, history, today, to, prefer, blocked)
        val sessions = LinkedHashMap<LocalDate, Gym.Session>()
        val lightWk = GymStore.lightWeek(ctx)
        for (dd in days) {
            val day = dd.date
            sessions[day] = if (!day.isBefore(today)) {
                val s = planned[day] ?: Gym.Session(day, Gym.Kind.NONE)
                val av = GymStore.avoid(ctx, day)
                var r = s
                for (part in av) r = Gym.afterFeel(r, part)
                if (lightWk != null && r.kind != Gym.Kind.NONE && !day.isBefore(lightWk.first) && !day.isAfter(lightWk.second)) r = r.copy(light = true)
                // travel days: any gym there is plain "Gym" at the normal load (no isometric or compound plan)
                if (r.kind != Gym.Kind.NONE && runCatching { TravelStore.isTravelDay(ctx, day) }.getOrDefault(false)) r = Gym.Session(day, Gym.Kind.ISO, travel = true)
                r
            } else pastSession(items, hevy, day)
        }
        val logged = hevy.mapNotNull { it.date(ZONE) }.toSet()
        val converted = items.any { isGym(it) && it.status == WorkoutStatus.PLANNED && it.date >= today.toString() && Gym.isGymEventName(it.name) }
        return Built(today, days, sessions, items, hevy, targets, logged, converted)
    }

    private fun pastSession(items: List<Workout>, hevy: List<HevyWorkout>, day: LocalDate): Gym.Session {
        val g = items.filter { it.date == day.toString() && isGym(it) }
        g.firstNotNullOfOrNull { Gym.liftOfEventName(it.name) }?.let { return Gym.Session(day, Gym.Kind.COMPOUND, it) }
        val h = hevy.filter { it.date(ZONE) == day }
        h.firstNotNullOfOrNull { it.lift }?.let { return Gym.Session(day, Gym.Kind.COMPOUND, it) }
        if (g.isNotEmpty() || h.isNotEmpty()) return Gym.Session(day, Gym.Kind.ISO)
        return Gym.Session(day, Gym.Kind.NONE)
    }

    /** How many times each lift is planned before [s] (from today), to pick the right step of its 4-session cycle. */
    private fun ordinal(b: Built, s: Gym.Session): Int =
        b.sessions.values.count { it.kind == Gym.Kind.COMPOUND && it.lift == s.lift && !it.date.isBefore(b.today) && it.date.isBefore(s.date) }

    fun workPlanFor(b: Built, s: Gym.Session): Gym.WorkPlan {
        val st = b.targets.tm.getValue(s.lift!!)
        if (s.light) return Gym.lightPlan(st.tm)
        return Gym.workPlan(st.tm, st.times + ordinal(b, s))
    }

    fun describe(b: Built, s: Gym.Session): String = if (s.travel) "Travel day · whatever gym you can find · about 25 min" else when (s.kind) {
        Gym.Kind.COMPOUND -> {
            val idx = b.sessions.values.count { it.kind == Gym.Kind.COMPOUND && !it.date.isBefore(b.today) && it.date.isBefore(s.date) } + b.targets.tm.values.sumOf { it.times }
            Gym.compoundDescription(s, workPlanFor(b, s), idx)
        }
        Gym.Kind.ISO -> Gym.isoDescription(b.targets.isoLb, s.avoid, Gym.legOnly(s), s.light)
        Gym.Kind.NONE -> ""
    }

    /** The gym a day's plan is for (what to put in the Start-in-Hevy routine title). */
    fun routineTitle(ctx: Context, s: Gym.Session): String = when (s.kind) {
        Gym.Kind.COMPOUND -> "Compound · ${s.lift!!.suffix}"
        else -> GymHours.ISO_PREFIX + GymStore.defaultGymName(ctx)
    }

    // ---------------------------------------------------------------- what the card and pages say about the plan

    /** "Last squat: 3×5 @ 145 lb · RPE avg 8.2 · 9 days ago" or null. */
    fun lastTime(b: Built, s: Gym.Session): String? {
        if (s.kind == Gym.Kind.COMPOUND) {
            val l = s.lift!!
            for (w in b.hevy.sortedByDescending { it.start }) {
                val ex = w.exercises.firstOrNull { Gym.liftOfExercise(it.title) == l } ?: continue
                val work = ex.logs.filter { !it.warmup }
                if (work.isEmpty()) continue
                val rpes = work.map { it.rpe }
                val anyAssumed = work.any { it.rpeAssumed }
                val ago = w.date(ZONE)?.let { ChronoUnit.DAYS.between(it, b.today) }
                return "Last ${l.label.lowercase()}: ${work.size}×${work.last().reps} @ ${Gym.n1(work.maxOf { it.weightLb })} lb" +
                    " · RPE avg ${Gym.n1(Math.rint(rpes.average() * 10) / 10)}" + (if (anyAssumed) "*" else "") + (ago?.let { " · $it days ago" } ?: "")
            }
            return null
        }
        val w = b.hevy.filter { it.lift == null }.maxByOrNull { it.start ?: java.time.Instant.EPOCH } ?: return null
        val ago = w.date(ZONE)?.let { ChronoUnit.DAYS.between(it, b.today) }
        return "Last isometric: ${w.exercises.size} exercises" + (ago?.let { " · $it days ago" } ?: "")
    }

    /** "Next compound: Tue 8 Dec · Squat (in 4 days)" for isometric days. */
    fun nextCompound(b: Built): String? {
        val s = b.sessions.values.filter { it.kind == Gym.Kind.COMPOUND && it.date.isAfter(b.today) }.minByOrNull { it.date } ?: return null
        val n = ChronoUnit.DAYS.between(b.today, s.date)
        return "Next compound: ${Gym.dayLabel(s.date)} · ${s.lift!!.label} (in $n day${if (n == 1L) "" else "s"})"
    }

    /** Minutes after midnight when the day's run ends plus ten minutes, or null. */
    fun afterRunMin(b: Built, d: LocalDate): Int? {
        val r = b.runs(d).filter { it.status != WorkoutStatus.RACE }.maxByOrNull { it.seconds } ?: return null
        val sl = r.startLocal ?: return null
        if (sl.length < 16) return null
        val m = (sl.substring(11, 13).toIntOrNull() ?: return null) * 60 + (sl.substring(14, 16).toIntOrNull() ?: return null)
        // a run planned without a time starts at 00:00 in intervals.icu: no real time to add to
        if (m == 0) return null
        return (m + r.seconds / 60 + 10).takeIf { it < 24 * 60 }
    }

    /**
     * The session the calendar has for [d]: the planned intervals.icu gym event wins over the app's re-plan until the user applies the
     * re-plan suggestion (which renames the event). A body part the user flagged still turns it into the app's safer session.
     */
    fun calendarSession(b: Built, d: LocalDate): Gym.Session? {
        val s = b.session(d)
        if (s != null && s.avoid.isNotEmpty()) return s
        val ev = b.plannedGym(d) ?: return s
        val light = s?.light ?: false
        val l = Gym.liftOfEventName(ev.name)
        return when {
            l != null -> if (s?.kind == Gym.Kind.COMPOUND && s.lift == l) s else Gym.Session(d, Gym.Kind.COMPOUND, l, light = light)
            Gym.isIsoEventName(ev.name) -> if (s?.kind == Gym.Kind.ISO) s else Gym.Session(d, Gym.Kind.ISO, light = light)
            else -> s
        }
    }

    fun hhmm(min: Int) = String.format(java.util.Locale.US, "%02d:%02d", min / 60, min % 60)

    fun bodyweightLb(ctx: Context): Double = Prefs.snapshot(ctx)?.weight?.let { Gym.kgToLb(it) } ?: 183.0

    /** Gym sessions logged in Hevy (one per day). */
    fun sessionDates(b: Built): List<LocalDate> = b.logged.toList()

    /** Completed gym days from intervals.icu too (a session done but not in Hevy still counts for the streak). */
    fun doneDates(b: Built): Set<LocalDate> = b.logged + b.items.filter { isGym(it) && it.status == WorkoutStatus.DONE }.mapNotNull { runCatching { LocalDate.parse(it.date) }.getOrNull() }
}

/** Pulls intervals.icu and Hevy into the caches, copies planned load onto completed gym activities that have none. */
object GymSync {
    private val running = java.util.concurrent.atomic.AtomicBoolean(false)

    fun stale(ctx: Context, maxAgeMin: Long = 30): Boolean =
        System.currentTimeMillis() - GymStore.itemsAt(ctx) > maxAgeMin * 60_000 || (SecureKey.hasHevy(ctx) && System.currentTimeMillis() - GymStore.hevyAt(ctx) > maxAgeMin * 60_000)

    @Volatile private var lastAuto = 0L
    private const val AUTO_GAP_MS = 2 * 60_000L

    /** Whether a screen may start a refresh by itself: stale data, and no try of its own in the last [AUTO_GAP_MS]. */
    fun autoDue(stale: Boolean, lastTry: Long, now: Long): Boolean = stale && (now < lastTry || now - lastTry >= AUTO_GAP_MS)

    /**
     * For a card that redraws when the refresh is done. A failed refresh (no signal, Hevy down) leaves the data stale, so without the
     * pause the redraw would start the next refresh at once, for as long as it keeps failing.
     */
    fun autoRefresh(ctx: Context, onDone: () -> Unit) {
        val now = System.currentTimeMillis()
        if (!autoDue(stale(ctx), lastAuto, now)) return
        lastAuto = now
        refreshAsync(ctx) { onDone() }
    }

    /** Runs on a background thread; [onDone] gets an error text (or null) on the main thread's behalf of the caller (call runOnUiThread). */
    private val again = java.util.concurrent.atomic.AtomicBoolean(false)
    private val waiting = java.util.concurrent.ConcurrentLinkedQueue<(String?) -> Unit>()

    fun refreshAsync(ctx: Context, onDone: (String?) -> Unit = {}) {
        // atomic claim: two callers can't both start. A call while one runs (e.g. right after Apply, while an older read is in flight)
        // runs once more afterwards, so the calendar read is never older than the write; its caller is told when that read is done.
        if (!running.compareAndSet(false, true)) { again.set(true); waiting.add(onDone); return }
        val app = ctx.applicationContext
        Thread {
            var err: String?
            do {
                again.set(false)
                err = try { refresh(app); null } catch (e: Exception) { ErrText.shown("GymData", e) }
            } while (again.get())
            running.set(false)
            onDone(err)
            while (true) { val w = waiting.poll() ?: break; runCatching { w(err) } }
            if (again.get()) refreshAsync(app)
        }.start()
    }

    /** Holds [IcuWriteLock] for the whole run: the periodic refresh, the gym check worker and the screens never write at the same time. */
    fun refresh(ctx: Context) = IcuWriteLock.hold { refreshLocked(ctx) }

    private fun refreshLocked(ctx: Context) {
        val mark = WriteTally.mark()
        var problem: String? = null
        val creds = Prefs.credentials(ctx)
        if (creds != null) {
            try {
                val today = LocalDate.now()
                val items = IcuApi(creds).fetchRange(today.minusDays(GymPlan.PAST_DAYS), today.plusDays(GymPlan.AHEAD_DAYS))
                val fixed = copyPlannedLoad(ctx, creds, items)
                GymStore.saveItems(ctx, fixed)
            } catch (e: Exception) { problem = "intervals.icu: ${ErrText.shown("GymData", e)}" }
        }
        val key = SecureKey.loadHevy(ctx)
        if (key != null) {
            try {
                val api = HevyApi(key)
                GymStore.saveHevy(ctx, api.workouts())
                runCatching { GymStore.saveRoutines(ctx, api.routines()) }
                if (System.currentTimeMillis() - GymStore.musclesAt(ctx) > 7 * 24 * 3600_000L)
                    runCatching { GymStore.saveMuscles(ctx, api.templateMuscles()) }.onFailure { DebugLog.error("gym muscles", it) }
            } catch (e: Exception) { problem = (problem?.plus("; ") ?: "") + "Hevy: ${ErrText.shown("GymData", e)}" }
        }
        if (creds != null) runCatching { linkActivities(ctx, creds) }.onFailure { DebugLog.error("gym linking", it) }
        if (creds != null) runCatching { addAvgHr(ctx, creds) }.onFailure { DebugLog.error("gym avg heart rate", it) }
        if (creds != null && problem == null) runCatching { GymRollRun.run(ctx, creds) }.onFailure { DebugLog.error("gym roll-forward", it) }
        if (creds != null && problem == null) runCatching { RunTargetsRun.auto(ctx, creds) }.onFailure { DebugLog.error("run targets auto", it) }
        if (creds != null) runCatching { RunRating.rateRecent(ctx, creds) }.onFailure { DebugLog.error("run rating", it) }
        runCatching { refreshDescriptions(ctx, creds) }.onFailure { DebugLog.error("training-max descriptions", it) }
        // Something was written to intervals.icu (created / paired / renamed / deleted / load): the snapshot fetched earlier is stale, so Today
        // would show the old state. Fetch it again and re-render; allowed in quiet hours, as it follows a write that already happened.
        if (creds != null && WriteTally.wroteSince(mark)) runCatching {
            val history = Prefs.historyNeeded(ctx)
            Prefs.saveSnapshot(ctx, IcuApi(creds).fetchSnapshot(historyDays = history.toLong(), knownForms = Prefs.formCache(ctx)), history)
            WidgetRenderer.renderAll(ctx)
            DebugLog.decision(ctx, "gym sync: wrote to intervals.icu → snapshot fetched again")
        }.onFailure { DebugLog.error("gym sync: snapshot refetch after writes", it) }
        if (problem != null) throw IOException(problem)
    }

    /**
     * When a lift's training max has changed since its description was last written, the description of the next upcoming planned
     * event for that lift is rewritten with the new weights (description only: name, date and load stay). Logged in the history.
     */
    private fun refreshDescriptions(ctx: Context, creds: Credentials?) {
        if (creds == null) return
        val b = GymPlan.build(ctx)
        val api = GymIcu(creds)
        for (l in Gym.Lift.entries) {
            val tm = b.targets.tm.getValue(l).tm
            val prev = GymStore.descTm(ctx, l)
            if (prev == null) { GymStore.setDescTm(ctx, l, tm); continue }
            if (Math.abs(prev - tm) < 0.01) continue
            val s = b.sessions.values.filter { it.kind == Gym.Kind.COMPOUND && it.lift == l && !it.date.isBefore(b.today) }.minByOrNull { it.date }
            val ev = s?.let { b.plannedGym(it.date) }
            if (s == null || ev?.eventId == null) { GymStore.setDescTm(ctx, l, tm); continue }
            FixWrite.event(ctx, api, ev.eventId!!, ev.date, FixLog.Why.TM_UPDATE, "${ev.name} · training max ${l.label} ${Gym.n1(tm)} lb",
                org.json.JSONObject().put("description", GymPlan.describe(b, s)))
            GymStore.setDescTm(ctx, l, tm)
        }
    }

    /**
     * The manual activities this app created (the Strava copy is read-only) get the session's average heart rate on their description,
     * from Health Connect, Hevy or a watch activity ([GymHr]), when one is found within 14 days. Written through [FixWrite], so it is in the
     * change history with Undo; once per activity.
     */
    private fun addAvgHr(ctx: Context, creds: Credentials) {
        val api = GymIcu(creds)
        val hevy = GymStore.hevyWorkouts(ctx)
        val items = GymStore.items(ctx)
        val done = GymStore.copied(ctx)
        val since = LocalDate.now().minusDays(14).toString()
        for (r in FixLog.all(ctx).filter { it.kind == FixLog.Kind.ACTIVITY_CREATED && it.why == FixLog.Why.MANUAL_GYM && !it.undone && it.date >= since && ("H:" + it.target) !in done }) {
            val h = hevy.filter { it.date()?.toString() == r.date }.maxByOrNull { it.exercises.size } ?: continue
            val res = GymHr.find(ctx, h, items.filter { it.activityId != r.target }, creds)
            val line = GymHr.avgLine(res) ?: continue
            val cur = runCatching { api.getActivity(r.target) }.getOrNull() ?: continue
            val desc = if (cur.isNull("description")) "" else cur.optString("description")
            if (!desc.contains("Avg HR")) FixWrite.activity(ctx, api, r.target, r.date, FixLog.Why.GYM_FIX, r.title, org.json.JSONObject().put("description", (desc + "\n" + line).trim()))
            GymStore.addCopied(ctx, "H:" + r.target)
            DebugLog.decision(ctx, "gym hr: ${r.target} on ${r.date} ← $line")
        }
    }

    /**
     * Fixes gym sessions that reached intervals.icu from Hevy without a name, type, time or load (see [GymLink]) and pairs them
     * with the day's planned gym event. Recent days on every refresh; once, a backfill over the whole Hevy history (one per day).
     * Every write is logged in the change history.
     */
    private fun linkActivities(ctx: Context, creds: Credentials) {
        val hevy = GymStore.hevyWorkouts(ctx)
        val today = LocalDate.now()
        val backfill = !GymStore.flag(ctx, "gym_link_backfilled_v2")
        val from = if (backfill) (hevy.mapNotNull { it.date() }.minOrNull() ?: today.minusDays(365)).coerceAtMost(today.minusDays(365)) else today.minusDays(14)
        val items = if (backfill) IcuApi(creds).fetchRange(from, today) else GymStore.items(ctx).filter { it.date >= from.toString() && it.date <= today.toString() }
        val allActs = items.filter { it.status == WorkoutStatus.DONE && it.activityId != null }
        // Strava activities are read-only through the intervals.icu API: writing to them fails, so they are never edited
        val acts = allActs.filter { !GymLink.isStravaId(it.activityId) }
        val planned = items.filter { GymPlan.isGym(it) && it.eventId != null && it.status != WorkoutStatus.DONE }
        val done = GymStore.copied(ctx).filter { it.startsWith("L:") }.map { it.removePrefix("L:") }.toSet()
        val api = GymIcu(creds)
        val undoneDays = FixLog.undoneDeleteDates(ctx)
        var n = 0
        val hevyIn = hevy.filter { h -> h.date()?.let { !it.isBefore(from) } == true }
        DebugLog.decision(ctx, "gym link: ${hevyIn.size} Hevy workouts since $from, ${acts.size} editable + ${allActs.size - acts.size} Strava activities, ${planned.size} planned gym events")
        val copies = GymLink.copies(allActs)
        val fixes = GymLink.plan(acts, planned, hevyIn, done, copies = copies)
        if (fixes.isEmpty()) for (h in hevyIn.filter { it.date()?.let { d -> !d.isBefore(today.minusDays(3)) } == true }) {
            val d = h.date()?.toString()
            DebugLog.decision(ctx, "gym link: no fix for Hevy '${h.title}' on $d: " + when {
                allActs.none { it.date == d } -> "no intervals.icu activity that day yet"
                acts.none { it.date == d } -> "only a Strava activity that day (read-only)"
                else -> "activities there are already handled or not gym (${acts.filter { it.date == d }.joinToString { "${it.activityId} '${it.name}'" }})"
            })
        }
        zeroCopies(ctx, api, allActs, copies)
        // sessions named Isometric that Hevy shows were compounds: renamed (logged, undoable)
        val appMade = FixLog.all(ctx).filter { it.why == FixLog.Why.MANUAL_GYM && it.kind == FixLog.Kind.ACTIVITY_CREATED && !it.undone }.map { it.target }.toSet()
        for (f in GymLink.renames(acts, hevyIn, appMade)) {
            DebugLog.decision(ctx, "gym link: ${f.date} Hevy logged ${f.name} → renaming ${f.activityId}")
            runCatching { FixWrite.activity(ctx, api, f.activityId, f.date.toString(), FixLog.Why.GYM_FIX, f.name!!, f.body(false)) }
                .onFailure { DebugLog.error("gym link: renaming ${f.activityId} failed", it) }
        }
        // a Hevy day with only the Strava session: a load-0 copy, paired with the plan so it shows as done
        createManualFromStrava(ctx, api, allActs, planned, hevyIn)
        for (f in fixes) {
            DebugLog.decision(ctx, "gym link: activity ${f.activityId} on ${f.date} ← ${listOfNotNull(f.name?.let { "name '$it'" }, f.type?.let { "type $it" }, f.seconds?.let { "${it / 60} min" }, f.load?.let { "load $it" }, f.description?.let { "description" }, f.pairEventId?.let { "pair event $it" }, f.deleteIds.takeIf { it.isNotEmpty() }?.let { "delete ${it.size} placeholder" }).joinToString(", ")}")
            val why = if (f.name == null && f.type == null && f.seconds == null && f.load == null && f.description == null && f.pairEventId != null) FixLog.Why.PAIRING else FixLog.Why.GYM_FIX
            val title = f.name ?: acts.firstOrNull { it.activityId == f.activityId }?.name ?: "Gym session"
            fun write(withPair: Boolean) {
                val body = f.body(withPair)
                if (body.length() > 0) FixWrite.activity(ctx, api, f.activityId, f.date.toString(), why, title, body)
            }
            // pairing not accepted: write the rest without it
            val ok = runCatching { write(true) }.recoverCatching { if (f.pairEventId != null) write(false) else throw it }
                .onFailure { DebugLog.error("gym link: write to activity ${f.activityId} failed", it) }.isSuccess
            if (!ok) continue
            n++
            // The Garmin activity is the gym session: the Hevy placeholder goes. Its fields are saved in the change log first and Undo
            // re-creates it as a manual activity; a day where that Undo was used is left alone. A failed delete is retried next time.
            var removed = true
            val keepDay = f.date.toString() in undoneDays
            if (keepDay && f.deleteIds.isNotEmpty()) DebugLog.decision(ctx, "gym link: ${f.date} placeholder removal was undone before, leaving it")
            for (id in if (keepDay) emptyList() else f.deleteIds) runCatching { FixWrite.deleteActivity(ctx, api, id, f.date.toString(), "Hevy placeholder next to ${title}") }.onFailure { removed = false; DebugLog.error("gym link: removing placeholder $id failed", it) }
            if (removed) GymStore.addCopied(ctx, "L:" + f.activityId)
        }
        if (backfill) GymStore.setFlag(ctx, "gym_link_backfilled_v2")
        if (n > 0) runCatching { GymStore.saveItems(ctx, IcuApi(creds).fetchRange(today.minusDays(GymPlan.PAST_DAYS), today.plusDays(GymPlan.AHEAD_DAYS))) }
    }

    /**
     * The app's copies of Strava gym sessions ([GymLink.copies]) keep load 0: the Strava session carries intervals.icu's heart-rate load,
     * so any load on a copy would count the session twice. Logged in the change history.
     */
    private fun zeroCopies(ctx: Context, api: GymIcu, acts: List<Workout>, copies: Set<String>) {
        val today = LocalDate.now().toString()
        for (w in acts.filter { it.activityId in copies }) {
            val strava = GymLink.stravaGymLoad(acts, w.date)
            val target = GymLink.copyLoadDecision(w.load, w.plannedLoad, strava, GymLink.stravaGymSynced(acts, w.date, today)) ?: continue
            if (target > 0) {
                // the one exception to "the copy stays at 0": the Strava session has no load (no heart rate), so the planned load goes on the copy
                DebugLog.decision(ctx, "gym copy: ${w.date} ${w.activityId} has load ${w.load}, the Strava session has $strava (no heart rate) → planned load $target")
                val ok = runCatching { FixWrite.activity(ctx, api, w.activityId!!, w.date, FixLog.Why.PLANNED_LOAD, w.name, org.json.JSONObject().put("icu_training_load", target)) }
                    .onFailure { DebugLog.error("gym copy: planned load on ${w.activityId} failed", it) }.isSuccess
                if (ok) GymStore.addCopied(ctx, w.activityId!!)   // recognised as put there by this rule (not undone by the zeroing above)
            } else {
                DebugLog.decision(ctx, "gym copy: ${w.date} ${w.activityId} has load ${w.load} next to the Strava session (load $strava) → load ${GymLink.COPY_LOAD}")
                runCatching { FixWrite.activity(ctx, api, w.activityId!!, w.date, FixLog.Why.MANUAL_GYM, w.name, org.json.JSONObject().put("icu_training_load", GymLink.COPY_LOAD)) }
                    .onFailure { DebugLog.error("gym copy: zeroing ${w.activityId} failed", it) }
            }
        }
    }

    /**
     * A Hevy day whose only gym activity is a Strava one (read-only in intervals.icu): create a manual WeightTraining activity with
     * Hevy's start and duration, load 5 / 10 and the ratings description, then pair it with the day's plan event when possible.
     * Logged in the change history; Undo deletes the manual activity. Once per day (the app's own activity then hides the Strava one).
     */
    private fun createManualFromStrava(ctx: Context, api: GymIcu, acts: List<Workout>, planned: List<Workout>, hevy: List<HevyWorkout>) {
        val made = GymStore.copied(ctx)
        // days the gym logger already uploaded a heart-rate activity for get no manual copy (no duplicate)
        val logged = runCatching { GymLogStore.uploadedDays(ctx) }.getOrDefault(emptySet())
        for (m in GymLink.planManual(acts, planned, hevy, made.filter { it.startsWith("M:") }.map { it.removePrefix("M:") }.toSet() + logged)) {
            DebugLog.decision(ctx, "gym manual: ${m.date} Strava ${m.stravaIds} is read-only → creating '${m.name}' ${m.seconds / 60} min load ${m.load}, plan event ${m.pairEventId}")
            // the marker goes in first: a kill after the POST can't make the next run create a second copy; removed again if the POST fails
            GymStore.addCopied(ctx, "M:" + m.date, sync = true)
            val made = runCatching { api.createManualActivity(m) }.onFailure {
                DebugLog.error("gym manual: creating the activity for ${m.date} failed", it)
                // refused: nothing was created, so the marker goes again; a dropped connection is unknown, so the marker stays (no second copy)
                if (FixWrite.refused(it)) GymStore.removeCopied(ctx, "M:" + m.date)
            }
            val id = made.getOrNull() ?: continue
            var paired = false
            if (m.pairEventId != null) paired = runCatching { api.putActivity(id, org.json.JSONObject().put("paired_event_id", m.pairEventId)
                // pairing can take the plan's name; the name (from Hevy) and load 0 are written with it
                .put("name", m.name).put("icu_training_load", m.load)) }
                .onFailure { DebugLog.error("gym manual: pairing $id with event ${m.pairEventId} failed", it) }.isSuccess
            val after = org.json.JSONObject().put("name", m.name).put("type", "WeightTraining").put("moving_time", m.seconds).put("icu_training_load", m.load)
            if (paired) after.put("paired_event_id", m.pairEventId)
            FixLog.add(ctx, FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), m.date.toString(), FixLog.Why.MANUAL_GYM, FixLog.Kind.ACTIVITY_CREATED, id, m.name,
                null, after, note = "Strava copy ${m.stravaIds.joinToString()} is read-only in intervals.icu"))
            DebugLog.decision(ctx, "gym manual: created $id for ${m.date}, paired=$paired")
        }
    }

    /**
     * The one automatic write: a completed WeightTraining activity with no (zero) load gets the load of the planned event it was paired
     * with. Logged in the change history. Returns the list with the copied loads filled in.
     */
    private fun copyPlannedLoad(ctx: Context, creds: Credentials, items: List<Workout>): List<Workout> {
        val api = GymIcu(creds)
        val done = GymStore.copied(ctx)
        // the app's copies of Strava sessions keep load 0 (the Strava one has the heart-rate load)
        val copies = GymLink.copies(items)
        return items.map { w ->
            val id = w.activityId
            // an editable (non-Strava) gym activity that intervals.icu has at load 0 (no heart rate) takes the planned load, once it has synced
            if (id != null && id !in copies && GymPlan.isGym(w) && w.status == WorkoutStatus.DONE && w.load <= 0 && w.plannedLoad > 0 && id !in done &&
                (w.date < LocalDate.now().toString() || w.seconds > 0)) {
                try {
                    FixWrite.activity(ctx, api, id, w.date, FixLog.Why.PLANNED_LOAD, w.name, org.json.JSONObject().put("icu_training_load", w.plannedLoad))
                    GymStore.addCopied(ctx, id)
                    w.copy(load = w.plannedLoad)
                } catch (e: Exception) { w }
            } else w
        }
    }
}
