package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The gym logger on the phone: the workout in progress (filesDir/gymlog/live.json, written on every change so a crash or a kill
 * loses nothing; Resume puts it back exactly, elapsed time included) and a short list of finished ones (filesDir/gymlog/done.json:
 * the day, the routine and the intervals.icu activity this app uploaded, so the manual gym entry never adds a second one that day).
 */
object GymLogStore {
    private fun dir(ctx: Context) = File(ctx.filesDir, "gymlog").apply { mkdirs() }
    fun liveFile(ctx: Context) = File(dir(ctx), "live.json")
    private fun doneFile(ctx: Context) = File(dir(ctx), "done.json")

    // ---------------------------------------------------------------- JSON

    private fun JSONObject.dbl(k: String): Double? = if (has(k) && !isNull(k)) optDouble(k).takeUnless { it.isNaN() } else null
    private fun JSONObject.int(k: String): Int? = if (has(k) && !isNull(k)) optInt(k) else null
    private fun JSONObject.str(k: String): String? = if (has(k) && !isNull(k)) optString(k).ifEmpty { null } else null

    private fun pset(s: PSet) = JSONObject().put("t", s.type).putOpt("kg", s.kg).putOpt("r", s.reps).putOpt("s", s.secs).putOpt("raw", s.raw)
    private fun pset(o: JSONObject) = PSet(o.optString("t", "normal"), o.dbl("kg"), o.int("r"), o.int("s"), o.str("raw"))

    private fun pex(p: PEx) = JSONObject().put("k", p.key).put("id", p.templateId).put("ti", p.title).put("rest", p.rest).put("n", p.notes)
        .putOpt("ss", p.supersetId).put("sets", JSONArray().apply { p.sets.forEach { put(pset(it)) } })
    private fun pex(o: JSONObject) = PEx(o.optString("k"), o.optString("id"), o.optString("ti"), o.optInt("rest", 90), o.optString("n"),
        o.optJSONArray("sets").objs().map { pset(it) }, o.str("ss"))

    private fun lset(s: LSet) = JSONObject().put("t", s.type).putOpt("kg", s.kg).putOpt("r", s.reps).putOpt("s", s.secs).putOpt("rpe", s.rpe)
        .put("d", s.done).putOpt("at", s.doneAtSec).putOpt("hp", s.hrPeak).putOpt("ha", s.hrAfterRest).putOpt("rt", s.restTakenSec)
    private fun lset(o: JSONObject) = LSet(o.optString("t", "normal"), o.dbl("kg"), o.int("r"), o.int("s"), o.dbl("rpe"), o.optBoolean("d"),
        o.int("at"), o.int("hp"), o.int("ha"), o.int("rt"))

    private fun lex(e: LEx) = JSONObject().put("k", e.key).put("id", e.templateId).put("ti", e.title).put("rest", e.rest).put("n", e.notes)
        .put("ri", e.routineIndex).put("tm", e.timed).putOpt("ss", e.supersetId).put("sets", JSONArray().apply { e.sets.forEach { put(lset(it)) } })
    private fun lex(o: JSONObject) = LEx(o.optString("k"), o.optString("id"), o.optString("ti"), o.optInt("rest", 90), o.optString("n"),
        o.optInt("ri", -1), o.optJSONArray("sets").objs().map { lset(it) }.toMutableList(), o.optBoolean("tm"), o.str("ss"))

    private fun JSONArray?.objs(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    fun toJson(st: LState): JSONObject = JSONObject().putOpt("rid", st.routineId).put("rt", st.routineTitle).putOpt("ev", st.eventId)
        .put("run", st.fromRun).put("start", st.startMs)
        .put("plan", JSONArray().apply { st.plan.forEach { put(pex(it)) } })
        .put("ex", JSONArray().apply { st.exercises.forEach { put(lex(it)) } })
        .put("order", JSONArray(st.order)).put("hr", JSONArray(st.hr))
        .put("ru", st.restUntilMs).putOpt("rk", st.restKey).put("rs", st.restSet).put("rst", st.restStartMs).putOpt("end", st.endMs)
        .put("hs", st.hevyState).putOpt("hid", st.hevyId).put("is", st.icuState).putOpt("iid", st.icuId).putOpt("irec", st.icuRecId)
        .put("ros", st.routineState).putOpt("rrec", st.routineRecId).putOpt("load", st.load)

    fun fromJson(o: JSONObject): LState {
        val hr = o.optJSONArray("hr")
        val order = o.optJSONArray("order")
        return LState(o.str("rid"), o.optString("rt"), if (o.has("ev") && !o.isNull("ev")) o.getLong("ev") else null, o.optBoolean("run"), o.getLong("start"),
            o.optJSONArray("plan").objs().map { pex(it) }, o.optJSONArray("ex").objs().map { lex(it) }.toMutableList(),
            if (order == null) ArrayList() else (0 until order.length()).map { order.optString(it) }.toMutableList(),
            if (hr == null) ArrayList() else (0 until hr.length()).map { hr.optInt(it) }.toMutableList(),
            o.optLong("ru"), o.str("rk"), o.optInt("rs", -1), o.optLong("rst"), if (o.has("end") && !o.isNull("end")) o.getLong("end") else null,
            o.optString("hs"), o.str("hid"), o.optString("is"), o.str("iid"), o.str("irec"), o.optString("ros"), o.str("rrec"), o.int("load"))
    }

    // ---------------------------------------------------------------- live workout

    /** Atomic write: a temp file synced to disk, then renamed over live.json (the previous good one stays as live.json.bak). */
    @Synchronized fun save(ctx: Context, st: LState) = write(ctx, toJson(st))

    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** [save] with the file write off the calling thread (the JSON is taken now, so later changes don't race it; writes keep their order). */
    fun saveAsync(ctx: Context, st: LState) {
        val o = toJson(st); val app = ctx.applicationContext
        writer.execute(Runnable { write(app, o) })
    }

    @Synchronized private fun write(ctx: Context, o: JSONObject) {
        runCatching {
            val f = liveFile(ctx)
            val t = File(f.path + ".tmp")
            java.io.FileOutputStream(t).use { it.write(o.toString().toByteArray(Charsets.UTF_8)); it.fd.sync() }
            if (f.exists()) runCatching { f.copyTo(File(f.path + ".bak"), overwrite = true) }
            if (!t.renameTo(f)) { f.delete(); if (!t.renameTo(f)) throw java.io.IOException("can't replace live.json") }
        }.onFailure { DebugLog.error("gym log: saving live.json failed", it) }
    }

    /** The workout in progress, or null; a damaged live.json falls back to live.json.bak. */
    @Synchronized fun load(ctx: Context): LState? {
        val f = liveFile(ctx)
        for (x in listOf(f, File(f.path + ".bak"))) {
            if (!x.exists()) continue
            runCatching { return fromJson(JSONObject(x.readText())) }.onFailure { DebugLog.error("gym log: reading ${x.name} failed", it) }
        }
        return null
    }

    fun hasLive(ctx: Context) = liveFile(ctx).exists() || File(liveFile(ctx).path + ".bak").exists()

    /** Removes the workout in progress (after the queued writes, so a late one can't bring it back). */
    fun clear(ctx: Context) {
        val app = ctx.applicationContext
        runCatching { writer.submit(Runnable { }).get() }
        synchronized(this) { runCatching { liveFile(app).delete(); File(liveFile(app).path + ".bak").delete() } }
    }

    // ---------------------------------------------------------------- finished workouts

    class Done(val date: String, val startMs: Long, val seconds: Int, val routineId: String?, val title: String, val activityId: String?, val hevyId: String?)

    fun done(ctx: Context): List<Done> = runCatching {
        JSONArray(doneFile(ctx).readText()).objs().map {
            Done(it.optString("d"), it.optLong("st"), it.optInt("s"), it.str("rid"), it.optString("ti"), it.str("aid"), it.str("hid"))
        }
    }.getOrDefault(emptyList())

    /** Adds or replaces the record of one finished workout (by start time); keeps the newest 200. */
    @Synchronized fun putDone(ctx: Context, d: Done) {
        val list = (done(ctx).filter { it.startMs != d.startMs } + d).sortedBy { it.startMs }.takeLast(200)
        runCatching {
            doneFile(ctx).writeText(JSONArray().apply {
                list.forEach { put(JSONObject().put("d", it.date).put("st", it.startMs).put("s", it.seconds).putOpt("rid", it.routineId).put("ti", it.title)
                    .putOpt("aid", it.activityId).putOpt("hid", it.hevyId)) }
            }.toString())
        }.onFailure { DebugLog.error("gym log: saving done.json failed", it) }
    }

    /** Days (yyyy-MM-dd) that have a gym activity this app uploaded from the logger and that wasn't undone. */
    fun uploadedDays(ctx: Context): Set<String> {
        val undone = runCatching { FixLog.undoneTargets(ctx) }.getOrDefault(emptySet())
        return done(ctx).filter { it.activityId != null && it.activityId !in undone }.map { it.date }.toSet()
    }

    fun todayDone(ctx: Context, today: LocalDate = LocalDate.now()): Done? = done(ctx).lastOrNull { it.date == today.toString() }

    fun dateOf(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate().toString()
}
