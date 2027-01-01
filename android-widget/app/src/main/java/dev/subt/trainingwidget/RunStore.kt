package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

/**
 * A year of your activities and days as intervals.icu has them, with each run's laps, kept on the phone: for the expected distance, SubT by
 * target and the reports. Reads only. Everything in here can be read again from intervals.icu, so it stays out of backups.
 */
object RunStore {
    private const val ACTS = "run_acts.json"
    private const val LAPS = "run_laps.json"
    private const val WELL = "run_days.json"
    const val KEEP_DAYS = 760L
    private val LOCK = Any()

    data class Act(
        val id: String, val date: String, val type: String, val name: String, val metres: Double, val sec: Int, val load: Int, val climb: Double,
        val ftp: Double?, val strydCp: Double?, val eventId: Long?, val rpe: Int?, val race: Boolean, val maxHr: Double?, val lthr: Double?, val start: String = "",
        /** intervals.icu's own eFTP from this run, and the effort it took it from. */
        val eftp: Double? = null, val eftpSec: Int? = null, val eftpWatts: Double? = null,
    ) {
        val isRun get() = type.contains("Run", true)
        val isWalk get() = type.equals("Walk", true) || type.equals("Hike", true)
        val isHike get() = type.equals("Hike", true)
    }
    data class Laps(val laps: List<SubtTarget.Lap>, val sub: SubtTarget.Score?, val at: Long)
    data class DayRow(val date: String, val steps: Int?, val sleepSec: Int?, val ctl: Double?, val atl: Double?, val rhr: Int?, val weight: Double?)

    private fun JSONObject.num(k: String): Double? = if (has(k) && !isNull(k)) optDouble(k).takeUnless { it.isNaN() } else null
    private fun JSONArray.num(i: Int): Double? = if (i < length() && !isNull(i)) optDouble(i).takeUnless { it.isNaN() } else null
    private class Mem<T>(var key: String = "", var v: T? = null)
    private val mActs = Mem<Map<String, Act>>(); private val mLaps = Mem<Map<String, Laps>>(); private val mDays = Mem<Map<String, DayRow>>()

    private fun <T> read(f: File, mem: Mem<Map<String, T>>, parse: (JSONObject) -> Map<String, T>): Map<String, T> = synchronized(mem) {
        if (!f.exists()) return emptyMap()
        val k = "${f.path}:${f.lastModified()}:${f.length()}"
        mem.v?.takeIf { mem.key == k }?.let { return it }
        val m = runCatching { parse(JSONObject(f.readText())) }.getOrDefault(emptyMap())
        mem.key = k; mem.v = m; m
    }
    private fun write(f: File, mem: Mem<*>, o: JSONObject) {
        synchronized(mem) {
            val t = File("${f.path}.tmp"); t.writeText(o.toString())
            if (!t.renameTo(f)) { f.writeText(o.toString()); t.delete() }
            mem.key = ""; mem.v = null
        }
    }

    // ---- activities
    fun actOf(o: JSONObject): Act? {
        val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null; val type = o.optString("type").takeIf { it.isNotBlank() && !o.isNull("type") } ?: return null
        return Act(id, o.optString("start_date_local").take(10), type, if (o.isNull("name")) "" else o.optString("name"), o.num("distance") ?: 0.0, (o.num("moving_time") ?: 0.0).toInt(),
            (o.num("icu_training_load") ?: 0.0).toInt(), o.num("total_elevation_gain") ?: 0.0, o.num("icu_ftp")?.takeIf { it > 0 }, o.num("StrydCP")?.takeIf { it > 0 },
            o.num("paired_event_id")?.toLong()?.takeIf { it > 0 }, o.num("icu_rpe")?.toInt(), o.optBoolean("race") || o.optString("sub_type") == "RACE", o.num("athlete_max_hr")?.takeIf { it > 0 }, o.num("lthr")?.takeIf { it > 0 },
            o.optString("start_date_local"), o.num("icu_pm_ftp")?.takeIf { it > 50 }, o.num("icu_pm_ftp_secs")?.toInt()?.takeIf { it > 0 }, o.num("icu_pm_ftp_watts")?.takeIf { it > 0 })
    }
    fun acts(ctx: Context): Map<String, Act> = read(File(ctx.filesDir, ACTS), mActs) { o -> o.optJSONArray("a").let { a -> (0 until (a?.length() ?: 0)).mapNotNull { i -> a!!.optJSONArray(i) } }.map { x ->
        Act(x.getString(0), x.getString(1), x.getString(2), x.getString(3), x.getDouble(4), x.getInt(5), x.getInt(6), x.getDouble(7), x.num(8), x.num(9), x.num(10)?.toLong(), x.num(11)?.toInt(),
            x.optBoolean(12), x.num(13), x.num(14), x.optString(15), x.num(16), x.num(17)?.toInt(), x.num(18)) }.associateBy { it.id } }
    fun saveActs(ctx: Context, m: Collection<Act>) = write(File(ctx.filesDir, ACTS), mActs, JSONObject().put("a", JSONArray().apply { m.sortedBy { it.date }.forEach { a ->
        fun n(v: Any?) = v ?: JSONObject.NULL
        put(JSONArray().put(a.id).put(a.date).put(a.type).put(a.name).put(a.metres).put(a.sec).put(a.load).put(a.climb).put(n(a.ftp)).put(n(a.strydCp)).put(n(a.eventId)).put(n(a.rpe)).put(a.race).put(n(a.maxHr)).put(n(a.lthr)).put(a.start).put(n(a.eftp)).put(n(a.eftpSec)).put(n(a.eftpWatts))) } }))

    // ---- laps
    fun lapsOf(o: JSONObject?): List<SubtTarget.Lap> = o?.optJSONArray("icu_intervals").let { a -> (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) } }.mapNotNull { l ->
        val sec = (l.num("moving_time") ?: l.num("elapsed_time") ?: return@mapNotNull null).toInt(); val v = l.num("average_speed") ?: return@mapNotNull null
        if (sec < 20 || v <= 0) null else SubtTarget.Lap(sec, v, l.num("average_watts")?.takeIf { it > 0 }, l.num("average_heartrate")?.takeIf { it > 0 }, l.optString("type")) }
    fun laps(ctx: Context): Map<String, Laps> = read(File(ctx.filesDir, LAPS), mLaps) { o -> o.keys().asSequence().associateWith { id ->
        val x = o.getJSONObject(id); val l = x.getJSONArray("l"); val s = x.optJSONArray("s")
        Laps((0 until l.length()).map { l.getJSONArray(it) }.map { SubtTarget.Lap(it.getInt(0), it.getDouble(1), it.num(2), it.num(3), if (it.optInt(4) == 1) "WORK" else "") },
            s?.let { SubtTarget.Score(it.getDouble(0), it.getInt(1), it.getBoolean(2), it.getBoolean(3), it.getDouble(4), it.getDouble(5), it.getDouble(6), it.getInt(7), it.getDouble(8), it.getDouble(9), it.getDouble(10), it.getDouble(11)) },
            x.optLong("t")) } }
    fun saveLaps(ctx: Context, m: Map<String, Laps>) {
        fun r(v: Double, k: Double = 1000.0) = Math.round(v * k) / k
        write(File(ctx.filesDir, LAPS), mLaps, JSONObject().apply { for ((id, x) in m) put(id, JSONObject().put("t", x.at).put("l", JSONArray().apply { x.laps.forEach { l ->
            put(JSONArray().put(l.sec).put(r(l.speed)).put(l.watts?.let { r(it, 10.0) } ?: JSONObject.NULL).put(l.hr?.let { r(it, 10.0) } ?: JSONObject.NULL).put(if (l.type == "WORK") 1 else 0)) } })
            .apply { x.sub?.let { s -> put("s", JSONArray().put(r(s.minutes)).put(s.reps).put(s.saved).put(s.hr).put(r(s.lo)).put(r(s.hi)).put(r(s.watts)).put(s.repSec).put(r(s.dev)).put(r(s.inMin)).put(r(s.over)).put(r(s.under))) } }) })
    }

    // ---- days
    fun days(ctx: Context): Map<String, DayRow> = read(File(ctx.filesDir, WELL), mDays) { o -> val a = o.getJSONArray("d"); (0 until a.length()).map { a.getJSONArray(it) }.map { x ->
        DayRow(x.getString(0), x.num(1)?.toInt(), x.num(2)?.toInt(), x.num(3), x.num(4), x.num(5)?.toInt(), x.num(6)) }.associateBy { it.date } }
    fun dayOf(o: JSONObject): DayRow? = o.optString("id").takeIf { it.length == 10 }?.let { DayRow(it, o.num("steps")?.toInt()?.takeIf { s -> s > 0 }, o.num("sleepSecs")?.toInt()?.takeIf { s -> s > 0 }, o.num("ctl"), o.num("atl"), o.num("restingHR")?.toInt()?.takeIf { s -> s > 0 }, o.num("weight")?.takeIf { s -> s > 0 }) }
    fun saveDays(ctx: Context, m: Collection<DayRow>) = write(File(ctx.filesDir, WELL), mDays, JSONObject().put("d", JSONArray().apply { m.sortedBy { it.date }.forEach { d ->
        fun n(v: Any?) = v ?: JSONObject.NULL
        put(JSONArray().put(d.date).put(n(d.steps)).put(n(d.sleepSec)).put(n(d.ctl)).put(n(d.atl)).put(n(d.rhr)).put(n(d.weight))) } }))

    // ---- what the app asks for
    /** SubT minutes of a run by its own target; null when this run's laps haven't been read yet. */
    fun subtMinutes(ctx: Context): Map<String, Double> = laps(ctx).mapValues { it.value.sub?.minutes ?: 0.0 }

    @Volatile private var recent: Pair<String, List<ExpDist.Lap>>? = null
    /** The laps of the last [ExpDist.DAYS] days before [today]. */
    fun recentLaps(ctx: Context, today: LocalDate = LocalDate.now()): List<ExpDist.Lap> {
        val f = File(ctx.filesDir, LAPS); val k = "$today:${f.path}:${f.lastModified()}:${f.length()}"
        recent?.takeIf { it.first == k }?.let { return it.second }
        val from = today.minusDays(ExpDist.DAYS).toString(); val a = acts(ctx)
        val l = laps(ctx).filterKeys { id -> a[id]?.let { it.date >= from && it.date <= today.toString() } == true }.values.flatMap { x -> x.laps.map { ExpDist.Lap(it.sec, it.speed, it.watts, it.hr) } }
        recent = k to l
        return l
    }
    /** The estimate for a planned run with no distance of its own in intervals.icu; null for anything else. */
    fun expected(ctx: Context, w: Workout): ExpDist.Result? {
        if (w.status == WorkoutStatus.DONE || !w.type.contains("Run", true) || (w.plannedDistanceM ?: w.distanceM) > 0 || w.stepTargets == null) return null
        return runCatching { ExpDist.of(ExpDist.decode(w.stepTargets), recentLaps(ctx)) }.getOrNull()
    }

    private fun sp(ctx: Context) = ctx.getSharedPreferences("run_store", Context.MODE_PRIVATE)

    /** From the background refresh: the last six weeks whole, then the year behind it in steps of 40 runs, so one refresh never takes long. */
    fun refresh(ctx: Context, creds: Credentials, force: Boolean, light: Boolean) {
        val left = sync(ctx, creds, 45, 60, force)
        if (left == 0 && !light) sync(ctx, creds, YEAR_BACK, 40)
    }
    /** Far enough back for the same month a year ago. */
    const val YEAR_BACK = 430L

    /**
     * Reads what is missing: the activity list and days ([back] days), then the laps of up to [max] runs, newest first. Runs read on the
     * day they were run are read once more a day later, as their plan can be paired or their laps cut late. Returns how many runs are left.
     */
    fun sync(ctx: Context, creds: Credentials, back: Long, max: Int, force: Boolean = false): Int = synchronized(LOCK) {
        val api = IcuApi(creds); val today = LocalDate.now(); val now = System.currentTimeMillis()
        val athlete = creds.athleteId
        if (sp(ctx).getString("who", null)?.let { it != athlete } == true) { for (f in listOf(File(ctx.filesDir, ACTS), File(ctx.filesDir, LAPS), File(ctx.filesDir, WELL))) f.delete(); sp(ctx).edit().clear().apply() }
        val fullDue = back > 60 && now - sp(ctx).getLong("full", 0L) > 24 * 3600_000L || back > sp(ctx).getLong("reach", 0L)
        val span = if (fullDue) back else minOf(back, 45L)
        if (force || fullDue || now - sp(ctx).getLong("recent", 0L) > 30 * 60_000L) {
            val from = today.minusDays(span); val floor = today.minusDays(KEEP_DAYS).toString()
            val fresh = ArrayList<Act>(); var a = from
            while (!a.isAfter(today)) { val b = minOf(today, a.plusDays(120)); fresh += api.fetchActivitiesRaw(a, b).mapNotNull { actOf(it) }; a = b.plusDays(1) }
            // the list read now replaces that stretch, so a deleted activity goes too
            saveActs(ctx, (acts(ctx).values.filter { it.date < from.toString() && it.date >= floor } + fresh).distinctBy { it.id })
            val w = api.fetchWellnessRange(from, today).mapNotNull { dayOf(it) }
            saveDays(ctx, (days(ctx).filterKeys { it < from.toString() && it >= floor } + w.associateBy { it.date }).values)
            sp(ctx).edit().putString("who", athlete).putLong("recent", now).apply { if (fullDue) putLong("full", now).putLong("reach", maxOf(back, sp(ctx).getLong("reach", 0L))) }.apply()
        }
        val have = laps(ctx); val since = today.minusDays(back).toString()
        val want = acts(ctx).values.filter { it.isRun && it.date >= since }.sortedByDescending { it.date }.filter { r ->
            val h = have[r.id] ?: return@filter true
            val day = runCatching { LocalDate.parse(r.date) }.getOrNull() ?: return@filter false
            !day.isBefore(today.minusDays(4)) && java.time.Instant.ofEpochMilli(h.at).atZone(java.time.ZoneId.systemDefault()).toLocalDate() <= day && today > day
        }
        if (want.isNotEmpty() && max > 0) {
            val got = api.fetchRunLaps(want.take(max), now)
            if (got.isNotEmpty()) { val ids = acts(ctx).keys; saveLaps(ctx, (laps(ctx) + got).filterKeys { it in ids }) }
            return (want.size - got.size).coerceAtLeast(0)
        }
        return 0
    }
}
