package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Locale

class HevySet(val type: String, val weightKg: Double?, val reps: Int?, val rpe: Double?, val durationSec: Int?) {
    fun toLog() = Gym.SetLog(type, Gym.kgToLb(weightKg ?: 0.0), reps ?: 0, rpe, durationSec)
}

class HevyExercise(val title: String, val templateId: String, val sets: List<HevySet>) {
    val logs: List<Gym.SetLog> get() = sets.map { it.toLog() }
}

class HevyWorkout(
    val id: String, val title: String, val start: Instant?, val end: Instant?, val exercises: List<HevyExercise>,
    /** Heart rate in Hevy's own workout JSON, when it has any (one value per sample), and its average. */
    val hr: List<Int> = emptyList(), val hrAvg: Int? = null,
) {
    fun date(zone: ZoneId = ZoneId.systemDefault()): LocalDate? = start?.atZone(zone)?.toLocalDate()
    /** The compound lift this session was built around, if it has one. */
    val lift: Gym.Lift? get() = exercises.firstNotNullOfOrNull { Gym.liftOfExercise(it.title) }
}

/** Reading Hevy's JSON into these classes (kept apart from the network so it can be tested). */
object HevyParse {
    private fun JSONObject.num(k: String): Double? = if (has(k) && !isNull(k)) optDouble(k).takeUnless { it.isNaN() } else null

    fun set(o: JSONObject) = HevySet(
        o.optString("type", "normal").ifBlank { "normal" }, o.num("weight_kg"),
        o.num("reps")?.toInt(), o.num("rpe"), o.num("duration_seconds")?.toInt(),
    )

    fun exercise(o: JSONObject): HevyExercise {
        val a = o.optJSONArray("sets") ?: JSONArray()
        return HevyExercise(o.optString("title"), o.optString("exercise_template_id"), (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { set(it) })
    }

    private fun instant(s: String?): Instant? = runCatching { OffsetDateTime.parse(s ?: return null).toInstant() }.getOrNull()

    /** Heart-rate samples in a workout's JSON under any of the usual names: numbers, or objects with bpm / heart_rate / value. */
    fun hrSamples(o: JSONObject): List<Int> {
        for (k in listOf("heart_rate_samples", "heart_rate", "hr_samples", "heartrate")) {
            val a = o.optJSONArray(k) ?: continue
            val v = (0 until a.length()).mapNotNull { i ->
                when (val x = a.opt(i)) {
                    is Number -> x.toInt()
                    is JSONObject -> listOf("bpm", "beats_per_minute", "heart_rate", "value").firstNotNullOfOrNull { f -> if (x.has(f) && !x.isNull(f)) x.optInt(f) else null }
                    else -> null
                }
            }.filter { it in 30..250 }
            if (v.isNotEmpty()) return v
        }
        return emptyList()
    }

    fun hrAvg(o: JSONObject): Int? = listOf("avg_heart_rate", "average_heart_rate", "avg_hr").firstNotNullOfOrNull { k -> if (o.has(k) && !o.isNull(k)) o.optInt(k).takeIf { it in 30..250 } else null }

    fun workout(o: JSONObject): HevyWorkout {
        val a = o.optJSONArray("exercises") ?: JSONArray()
        return HevyWorkout(o.optString("id"), o.optString("title"), instant(o.optString("start_time")), instant(o.optString("end_time")),
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { exercise(it) }, hrSamples(o), hrAvg(o))
    }

    fun workouts(arr: JSONArray?): List<HevyWorkout> =
        if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map { workout(it) }.sortedBy { it.start }

    /** A workout as far as a change goes: its id and when Hevy last updated it (the whole JSON when it has no updated_at). */
    private fun changeKey(o: JSONObject?): String? = o?.let { it.optString("id") + "|" + it.optString("updated_at").ifBlank { it.toString() } }

    /**
     * Hevy's first page of workouts ([page], newest first, [pageSize] a page) is the start of the cached list [cached], unchanged: nothing
     * was logged, edited or deleted at the top since the cache was read. A page shorter than [pageSize] is the whole list, so the cache
     * must be that long too.
     */
    fun sameTop(page: JSONArray, cached: JSONArray, pageSize: Int = 10): Boolean {
        val n = page.length()
        if (cached.length() < n || (n < pageSize && cached.length() != n)) return false
        for (i in 0 until n) {
            val k = changeKey(page.optJSONObject(i)) ?: return false
            if (k != changeKey(cached.optJSONObject(i))) return false
        }
        return true
    }
}

/** One exercise of a routine the app is about to create: a Hevy exercise template and its sets (weights in kg). */
class RoutineEx(val templateId: String, val title: String, val sets: List<Triple<String, Double?, Int>>, val rest: Int = 90, val notes: String = "")

class RoutineSpec(val title: String, val exercises: List<RoutineEx>, val notes: String = "")

/** Minimal Hevy client (https://api.hevyapp.com/v1). The key is only ever sent in the api-key header and never logged. */
class HevyApi(private val key: String) {
    private fun open(path: String, params: Map<String, String> = emptyMap(), method: String = "GET", body: JSONObject? = null): String {
        val q = if (params.isEmpty()) "" else "?" + params.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
        val conn: HttpURLConnection = Net.open(URL("$BASE$path$q"))
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15_000; conn.readTimeout = 25_000
            conn.setRequestProperty("api-key", key)
            conn.setRequestProperty("Accept", "application/json")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            DebugLog.net(conn, code)
            if (code == 401 || code == 403) throw IOException("Hevy rejected the API key (HTTP $code)")
            if (code !in 200..299) throw IOException("Hevy returned HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally { conn.disconnect() }
    }

    /** A cheap call to check the key: how many workouts Hevy has. */
    fun workoutCount(): Int = JSONObject(open("/workouts", mapOf("page" to "1", "pageSize" to "1"))).optInt("page_count", 0)

    private fun obj(path: String, params: Map<String, String> = emptyMap()) = JSONObject(open(path, params))

    /** The newest workouts (page 1 of [workouts], same page size), to see whether anything changed before reading every page. */
    fun firstPage(): JSONArray = obj("/workouts", mapOf("page" to "1", "pageSize" to "10")).optJSONArray("workouts") ?: JSONArray()

    /** Logged workouts, newest first, up to [maxPages] pages of 10. */
    fun workouts(maxPages: Int = 12): JSONArray {
        val out = JSONArray()
        var page = 1
        while (page <= maxPages) {
            val o = obj("/workouts", mapOf("page" to "$page", "pageSize" to "10"))
            val a = o.optJSONArray("workouts") ?: break
            for (i in 0 until a.length()) out.put(a.get(i))
            val count = o.optInt("page_count", page)
            if (page >= count) break
            page++
        }
        return out
    }

    fun routines(): JSONArray = paged("/routines", "routines", 10, 10)
    fun routineFolders(): JSONArray = paged("/routine_folders", "routine_folders", 10, 10)

    /** All exercise templates (id, title), 100 a page. */
    fun templates(maxPages: Int = 15): List<Pair<String, String>> {
        val a = paged("/exercise_templates", "exercise_templates", 100, maxPages)
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { it.optString("id") to it.optString("title") }.filter { it.first.isNotBlank() }
    }

    /** Exercise template id to Hevy's primary muscle group (primary_muscle_group), for the muscle-group card. */
    fun templateMuscles(maxPages: Int = 15): Map<String, String> {
        val a = paged("/exercise_templates", "exercise_templates", 100, maxPages)
        val out = HashMap<String, String>()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val id = o.optString("id"); val m = o.optString("primary_muscle_group")
            if (id.isNotBlank() && m.isNotBlank() && m != "null") out[id] = m
        }
        return out
    }

    private fun paged(path: String, field: String, size: Int, maxPages: Int): JSONArray {
        val out = JSONArray()
        var page = 1
        while (page <= maxPages) {
            val o = obj(path, mapOf("page" to "$page", "pageSize" to "$size"))
            val a = o.optJSONArray(field) ?: break
            for (i in 0 until a.length()) out.put(a.get(i))
            if (page >= o.optInt("page_count", page)) break
            page++
        }
        return out
    }

    /** First "id" in a create response ({"routine": {...}} or {"routine": [{...}]}). */
    private fun firstId(json: String, field: String): String {
        val o = JSONObject(json)
        val v = o.opt(field)
        val first = when (v) { is JSONArray -> v.optJSONObject(0); is JSONObject -> v; else -> null }
        return first?.opt("id")?.toString()?.takeIf { it.isNotBlank() && it != "null" } ?: throw IOException("Hevy didn't return an id")
    }

    fun createFolder(title: String): String =
        firstId(open("/routine_folders", method = "POST", body = JSONObject().put("routine_folder", JSONObject().put("title", title))), "routine_folder")

    fun createRoutine(spec: RoutineSpec, folderId: String?): String {
        val r = routineJson(spec)
        if (folderId != null) r.put("folder_id", folderId.toLongOrNull() ?: folderId)
        return firstId(open("/routines", method = "POST", body = JSONObject().put("routine", r)), "routine")
    }

    /** Replaces one of the routines this app created (never one of yours) with new target weights. */
    fun updateRoutine(id: String, spec: RoutineSpec) {
        open("/routines/" + URLEncoder.encode(id, "UTF-8"), method = "PUT", body = JSONObject().put("routine", routineJson(spec)))
    }

    fun createWorkout(title: String, description: String, start: Instant, end: Instant, exercises: List<RoutineEx>): String {
        val w = JSONObject().put("title", title).put("description", description).put("start_time", start.toString()).put("end_time", end.toString())
            .put("is_private", false).put("exercises", exercisesJson(exercises, withRest = false))
        return firstId(open("/workouts", method = "POST", body = JSONObject().put("workout", w)), "workout")
    }

    /** One routine as Hevy has it (GET /routines/{id}; the answer is {"routine": {...}}). */
    fun routine(id: String): JSONObject {
        val o = JSONObject(open("/routines/" + URLEncoder.encode(id, "UTF-8")))
        return when (val r = o.opt("routine")) { is JSONObject -> r; is JSONArray -> r.optJSONObject(0) ?: o; else -> o }
    }

    /** Replaces a routine with [routine] (PUT /routines/{id}, body {"routine": {title, notes, exercises}}): only on your tap, the old one kept for Undo. */
    fun putRoutineJson(id: String, routine: JSONObject) {
        open("/routines/" + URLEncoder.encode(id, "UTF-8"), method = "PUT", body = JSONObject().put("routine", routine))
    }

    /** Creates a routine exactly as given (POST /routines, body {"routine": {title, folder_id, notes, exercises}}); returns its id. */
    fun postRoutineJson(routine: JSONObject): String = firstId(open("/routines", method = "POST", body = JSONObject().put("routine", routine)), "routine")

    /** Logs a workout exactly as given (POST /workouts, body {"workout": {...}}); returns its id. Hevy's API has no way to delete one. */
    fun postWorkoutJson(workout: JSONObject): String = firstId(open("/workouts", method = "POST", body = JSONObject().put("workout", workout)), "workout")

    internal fun routineJson(spec: RoutineSpec) = JSONObject().put("title", spec.title).put("notes", spec.notes).put("exercises", exercisesJson(spec.exercises, withRest = true))

    private fun exercisesJson(list: List<RoutineEx>, withRest: Boolean) = JSONArray().apply {
        for (e in list) put(JSONObject().put("exercise_template_id", e.templateId).put("superset_id", JSONObject.NULL).put("notes", e.notes)
            .apply { if (withRest) put("rest_seconds", e.rest) }
            .put("sets", JSONArray().apply {
                // a negative "reps" means a timed set of that many seconds (planks, holds)
                for ((type, kg, reps) in e.sets) put(JSONObject().put("type", type).apply { if (kg != null) put("weight_kg", Math.round(kg * 10) / 10.0) }
                    .apply { if (reps < 0) put("duration_seconds", -reps) else put("reps", reps) })
            }))
    }

    companion object {
        const val BASE = "https://api.hevyapp.com/v1"

        /** The template whose title contains the first of [keys] that matches anything (shortest title wins). */
        fun matchTemplate(templates: List<Pair<String, String>>, keys: List<String>): Pair<String, String>? {
            for (k in keys) {
                val lk = k.lowercase(Locale.US)
                val hit = templates.filter { it.second.lowercase(Locale.US).contains(lk) }.minByOrNull { it.second.length }
                if (hit != null) return hit
            }
            return null
        }
    }
}
