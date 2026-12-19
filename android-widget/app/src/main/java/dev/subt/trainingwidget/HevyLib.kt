package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Your Hevy routines for the Calendar's library panel and the gym logger: routines and folders read live from Hevy (a copy kept so the
 * panel opens fast), the last time each was done, an estimated load, and putting one on a day in intervals.icu (on your tap, with Undo).
 * The estimate is only ever shown as "est": after the workout intervals.icu works the real load out from the H10 heart rate.
 */
object HevyLib {
    data class Folder(val id: String, val title: String, val index: Int)

    /** A routine; [json] is Hevy's own routine object (as text, so the panel's copy stays small and exact). */
    class Routine(val id: String, val title: String, val folderId: String?, val json: String) {
        val plan: List<PEx> by lazy { runCatching { planOf(JSONObject(json)) }.getOrDefault(emptyList()) }
    }

    /** One logged Hevy workout and the routine it came from (Hevy's routine_id, when it has one). */
    class Logged(val w: HevyWorkout, val routineId: String?)

    class Lib(val at: Long, val folders: List<Folder>, val routines: List<Routine>, val logged: List<Logged>)

    private fun file(ctx: Context) = File(ctx.filesDir, "hevy_lib.json")
    private fun sp(ctx: Context) = ctx.getSharedPreferences("hevy_lib", Context.MODE_PRIVATE)
    private fun JSONObject.str(k: String): String? = if (has(k) && !isNull(k)) opt(k)?.toString()?.ifBlank { null }?.takeIf { it != "null" } else null
    private fun JSONArray?.objs(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    /** Hevy's routine JSON as the logger's plan (weights in kg, timed sets in seconds). */
    fun planOf(r: JSONObject): List<PEx> = r.optJSONArray("exercises").objs().mapIndexed { i, e ->
        val sets = e.optJSONArray("sets").objs().map { s ->
            fun num(k: String) = if (s.has(k) && !s.isNull(k)) s.optDouble(k).takeUnless { it.isNaN() } else null
            PSet(s.optString("type", "normal").ifBlank { "normal" }, num("weight_kg"), num("reps")?.toInt(), num("duration_seconds")?.toInt(), s.toString())
        }
        PEx("r$i", e.optString("exercise_template_id"), e.optString("title"), e.optString("rest_seconds").toDoubleOrNull()?.toInt() ?: 90,
            if (e.isNull("notes")) "" else e.optString("notes"), sets, e.str("superset_id"))
    }

    fun parse(o: JSONObject): Lib {
        val folders = o.optJSONArray("folders").objs().map { Folder(it.optString("id"), it.optString("title"), it.optInt("index", 0)) }.sortedBy { it.index }
        val routines = o.optJSONArray("routines").objs().map { Routine(it.optString("id"), it.optString("title"), it.str("folder_id"), it.toString()) }
        val logged = o.optJSONArray("workouts").objs().map { Logged(HevyParse.workout(it), it.str("routine_id")) }.sortedByDescending { it.w.start }
        return Lib(o.optLong("at"), folders, routines, logged)
    }

    @Volatile private var memo: Pair<Long, Lib>? = null

    fun cached(ctx: Context): Lib? {
        val f = file(ctx)
        if (!f.exists()) return null
        memo?.let { if (it.first == f.lastModified()) return it.second }
        return runCatching { parse(JSONObject(f.readText())) }.getOrNull()?.also { memo = f.lastModified() to it }
    }

    /** Reads routines, folders and the latest 50 workouts from Hevy (blocking) and keeps a copy. */
    fun fetch(ctx: Context, key: String): Lib {
        val api = HevyApi(key)
        val routines = api.routines()
        val folders = runCatching { api.routineFolders() }.getOrDefault(JSONArray())
        val workouts = runCatching { api.workouts(maxPages = 5) }.getOrDefault(JSONArray())
        val o = JSONObject().put("at", System.currentTimeMillis()).put("folders", folders).put("routines", routines).put("workouts", workouts)
        runCatching { file(ctx).writeText(o.toString()) }.onFailure { DebugLog.error("hevy lib: saving the copy failed", it) }
        val lib = parse(o)
        memo = file(ctx).lastModified() to lib
        return lib
    }

    /** One routine fresh from Hevy (null when it can't be read). */
    fun routineFresh(ctx: Context, id: String): Routine? {
        val key = SecureKey.loadHevy(ctx) ?: return null
        val r = runCatching { HevyApi(key).routine(id) }.getOrNull() ?: return null
        return Routine(r.optString("id").ifBlank { id }, r.optString("title"), r.str("folder_id"), r.toString())
    }

    // ---------------------------------------------------------------- favourites (on the phone only)

    fun favourites(ctx: Context): Set<String> = sp(ctx).getStringSet("fav", emptySet()).orEmpty()
    fun toggleFavourite(ctx: Context, id: String) {
        val s = favourites(ctx).toMutableSet(); if (!s.add(id)) s.remove(id)
        sp(ctx).edit().putStringSet("fav", s).apply()
    }

    // ---------------------------------------------------------------- history and estimates

    /** Logged workouts of [r], newest first: Hevy's routine id, else the same title. */
    fun doneOf(lib: Lib, r: Routine): List<Logged> = lib.logged.filter { it.routineId == r.id || (it.routineId == null && it.w.title.equals(r.title, true)) }

    private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.US)

    /** "Last done 12 Dec · 27 min", or null. */
    fun lastDoneText(lib: Lib, r: Routine): String? {
        val l = doneOf(lib, r).firstOrNull()?.w ?: return null
        val d = l.date() ?: return null
        val min = if (l.start != null && l.end != null) ((l.end.epochSecond - l.start.epochSecond) / 60).toInt() else null
        return "Last done ${d.format(DAY)}" + (min?.takeIf { it > 0 }?.let { " · $it min" } ?: "")
    }

    /** The estimate and where it came from ("median of last 5", or "from sets" when nothing has been done yet). */
    class Est(val load: Int, val how: String, val seconds: Int)

    /**
     * Planned load: the median intervals.icu load of the last 5 gym activities of this routine (the days it was done in Hevy, and the
     * activities the logger uploaded), else the sets formula. [items]: the app's copy of intervals.icu items ([GymStore.items]).
     */
    fun estimate(ctx: Context, lib: Lib?, r: Routine, items: List<Workout>): Est {
        val gym = items.filter { it.status == WorkoutStatus.DONE && it.load > 0 && GymPlan.isGym(it) }
        val loads = ArrayList<Pair<String, Int>>()
        val days = lib?.let { doneOf(it, r) }.orEmpty().mapNotNull { it.w.date()?.toString() }.distinct()
        for (d in days) gym.filter { it.date == d }.maxByOrNull { it.load }?.let { loads += d to it.load }
        for (x in GymLogStore.done(ctx).filter { it.routineId == r.id && it.activityId != null })
            if (loads.none { it.first == x.date }) gym.firstOrNull { it.activityId == x.activityId }?.let { loads += x.date to it.load }
        val last = loads.sortedByDescending { it.first }.take(5).map { it.second }
        val secs = lib?.let { doneOf(it, r) }.orEmpty().take(5).mapNotNull { l -> if (l.w.start != null && l.w.end != null) (l.w.end.epochSecond - l.w.start.epochSecond).toInt() else null }
            .filter { it > 0 }
        val sec = GymLogCalc.median(secs) ?: GymLogCalc.formulaSeconds(r.plan)
        val med = GymLogCalc.median(last)
        return if (med != null) Est(med, "median of last ${last.size}", sec) else Est(GymLogCalc.planLoad(r.plan), "from sets", sec)
    }

    /** The last time each exercise template was done in Hevy: its sets (for the logger's PREVIOUS column and for "+ Add"). */
    fun previous(ctx: Context, lib: Lib?): Map<String, List<PSet>> {
        val out = HashMap<String, List<PSet>>()
        val all = (lib?.logged?.map { it.w }.orEmpty() + GymStore.hevyCached(ctx)).sortedByDescending { it.start }
        for (w in all) for (e in w.exercises) if (e.templateId.isNotBlank() && e.templateId !in out)
            out[e.templateId] = e.sets.map { PSet(it.type, it.weightKg, it.reps, it.durationSec) }
        return out
    }

    // ---------------------------------------------------------------- planning (your tap only)

    /**
     * Puts [r] on [date] in intervals.icu as a planned WeightTraining workout "Gym · <title>": the estimated load, the exercise list and a
     * last line `hevy-routine:<id>` (which tells the logger which routine to open). Undo removes the event again.
     */
    fun planOnDay(ctx: Context, r: Routine, date: LocalDate, est: Est): FixLog.Rec = IcuWriteLock.hold {
        if (PreviewStore.active(ctx)) throw IllegalStateException(PreviewStore.NOTHING_SAVED)
        val c = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        val name = "Gym · ${r.title}"
        val body = JSONObject().put("category", "WORKOUT").put("type", "WeightTraining").put("start_date_local", "${date}T00:00:00").put("name", name)
            .put("description", GymLogCalc.eventDescription(r.plan, r.id)).put("moving_time", est.seconds)
        if (est.load > 0) body.put("icu_training_load", est.load)
        val ath = java.net.URLEncoder.encode(c.athleteId, "UTF-8")
        val id = JSONObject(IcuHttp.request(c, "POST", "/athlete/$ath/events", body)).getLong("id")
        val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), date.toString(), FixLog.Why.CALENDAR, FixLog.Kind.EVENT_CREATED, id.toString(),
            "Added $name on ${Gym.dayLabel(date)}", null, JSONObject().put("name", name).put("icu_training_load", est.load))
        FixLog.add(ctx, rec)
        DebugLog.decision(ctx, "hevy lib: routine ${r.id} planned on $date as event $id, est load ${est.load} (${est.how}) (tap)")
        rec
    }

    /** Today's planned gym event in intervals.icu (id, name, description), or null. */
    fun todayGymEvent(ctx: Context, today: LocalDate = LocalDate.now()): JSONObject? {
        val c = Prefs.credentials(ctx) ?: return null
        val ev = runCatching { IcuApi(c).fetchEventsRaw(today, today) }.getOrDefault(emptyList())
        return ev.filter { it.optString("category") == "WORKOUT" }
            .firstOrNull { it.optString("type").contains("Weight", true) || it.optString("name").startsWith("Gym", true) || GymLogCalc.routineIdIn(it.optString("description")) != null }
    }

    fun zone(): ZoneId = ZoneId.systemDefault()
}
