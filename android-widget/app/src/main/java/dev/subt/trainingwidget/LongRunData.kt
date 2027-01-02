package dev.subt.trainingwidget

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.time.LocalDate
import kotlin.math.roundToInt

/** Number field or null when missing / JSON null / not a number. */
private fun JSONObject.num(k: String): Double? = if (has(k) && !isNull(k)) optDouble(k).takeUnless { it.isNaN() || it.isInfinite() } else null

/**
 * The phone side of the long-run report and the after-run prompt: a cache of recent runs (intervals.icu's own RPE, session RPE, carbs,
 * decoupling and load per activity), per-run numbers computed from the streams (cached, one file), the stomach scores (phone only),
 * and the two writes (icu_rpe, carbs_ingested), each made only when intervals.icu's field is still empty, read again right before the
 * write, and recorded in the change log with Undo.
 */
object LongRunStore {
    /** Bump when the stream maths changes, so cached runs are worked out again. */
    const val METRICS_V = 2

    private fun dir(ctx: Context) = File(ctx.filesDir, "longrun").apply { mkdirs() }
    private fun sp(ctx: Context) = ctx.getSharedPreferences("long_run", Context.MODE_PRIVATE)

    // ---------------------------------------------------------------- recent runs (from intervals.icu's activity list)

    data class RunRow(
        val id: String, val date: String, val name: String, val type: String, val secs: Int, val dist: Double?,
        val rpe: Int?, val sessionRpe: Double?, val carbs: Double?, val decoupling: Double?, val load: Int?,
        val watts: Double?, val ftp: Double?, val race: Boolean,
    ) {
        val isLong get() = LongRunMath.isLongRun(type, name, secs)
        val carbsPrompt get() = LongRunMath.carbsPrompt(type, name, secs, race)
        val gph get() = LongRunMath.gph(carbs, secs)
        val pctCp: Double? get() = if (watts != null && ftp != null && ftp > 0) watts / ftp else null

        fun toJson(): JSONObject = JSONObject().put("id", id).put("d", date).put("n", name).put("t", type).put("s", secs).putOpt("di", dist)
            .putOpt("rpe", rpe).putOpt("srpe", sessionRpe).putOpt("c", carbs).putOpt("dec", decoupling).putOpt("l", load)
            .putOpt("w", watts).putOpt("f", ftp).put("r", race)

        companion object {
            fun fromJson(o: JSONObject) = RunRow(o.optString("id"), o.optString("d"), o.optString("n"), o.optString("t"), o.optInt("s"), o.num("di"),
                o.num("rpe")?.roundToInt(), o.num("srpe"), o.num("c"), o.num("dec"), o.num("l")?.roundToInt(), o.num("w"), o.num("f"), o.optBoolean("r"))
        }
    }

    /** A run row from an intervals.icu activity (list or single GET): its own fields, nothing computed but g/h later. */
    fun rowOf(a: JSONObject): RunRow = RunRow(
        id = a.optString("id"), date = a.optString("start_date_local").take(10), name = if (a.isNull("name")) "" else a.optString("name"),
        type = if (a.isNull("type")) "" else a.optString("type"), secs = (a.num("moving_time") ?: a.num("elapsed_time") ?: 0.0).toInt(),
        dist = a.num("distance")?.takeIf { it > 0 },
        rpe = a.num("icu_rpe")?.roundToInt()?.takeIf { it > 0 },
        sessionRpe = a.num("session_rpe")?.takeIf { it > 0 },
        carbs = a.num("carbs_ingested")?.takeIf { it >= 0 },
        decoupling = a.num("decoupling"),
        load = a.num("icu_training_load")?.roundToInt(),
        watts = (a.num("icu_average_watts") ?: a.num("average_watts"))?.takeIf { it > 0 },
        ftp = a.num("icu_ftp")?.takeIf { it > 0 },
        race = a.optBoolean("race"),
    )

    private fun runsFile(ctx: Context) = File(dir(ctx), "runs.json")

    @Synchronized fun runs(ctx: Context): List<RunRow> = runCatching {
        val a = JSONArray(runsFile(ctx).readText())
        (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let { o -> RunRow.fromJson(o) } }
    }.getOrDefault(emptyList()).sortedBy { it.date }

    @Synchronized private fun saveRuns(ctx: Context, rows: List<RunRow>) {
        runCatching { runsFile(ctx).writeText(JSONArray().apply { rows.sortedBy { it.date }.forEach { put(it.toJson()) } }.toString()) }
    }

    /** Puts fresh rows over the cached ones (same id replaced), keeping the last 400 days. */
    @Synchronized fun mergeRuns(ctx: Context, fresh: List<RunRow>) {
        val m = LinkedHashMap<String, RunRow>()
        runs(ctx).forEach { m[it.id] = it }
        fresh.forEach { m[it.id] = it }
        val cut = LocalDate.now().minusDays(400).toString()
        saveRuns(ctx, m.values.filter { it.date >= cut })
    }

    fun runsAgeMs(ctx: Context): Long = System.currentTimeMillis() - sp(ctx).getLong("runs_at", 0L)

    /** Reads the last [days] days of activities from intervals.icu (one GET) into the cache. Network. */
    fun refreshRuns(ctx: Context, creds: Credentials, days: Long = 200): List<RunRow> {
        val today = LocalDate.now()
        val rows = IcuApi(creds).fetchActivitiesRaw(today.minusDays(days), today).map { rowOf(it) }.filter { LongRunMath.isRunType(it.type) && it.id.isNotBlank() }
        mergeRuns(ctx, rows)
        sp(ctx).edit().putLong("runs_at", System.currentTimeMillis()).apply()
        return runs(ctx)
    }

    // ---------------------------------------------------------------- per-run stream numbers

    private fun metricsFile(ctx: Context) = File(dir(ctx), "metrics.json")

    @Synchronized fun metrics(ctx: Context): JSONObject = runCatching { JSONObject(metricsFile(ctx).readText()) }.getOrDefault(JSONObject())

    @Synchronized fun putMetrics(ctx: Context, id: String, m: JSONObject) {
        val all = metrics(ctx)
        all.put(id, m)
        runCatching { metricsFile(ctx).writeText(all.toString()) }
    }

    fun metricsFor(ctx: Context, id: String): JSONObject? = metrics(ctx).optJSONObject(id)?.takeIf { it.optInt("v") == METRICS_V }

    /** Every stream of an activity (no type filter, so ground contact and form power come too when recorded). Network, read only. */
    fun fetchStreams(creds: Credentials, id: String): JSONArray =
        JSONArray(IcuHttp.request(creds, "GET", "/activity/" + URLEncoder.encode(id, "UTF-8") + "/streams"))

    /** Our streams out of intervals.icu's list: cadence per foot × 2, ground contact in ms. Missing streams stay empty. */
    fun parse(arr: JSONArray): LongRunMath.Streams {
        val m = HashMap<String, List<Double?>>()
        val rank = HashMap<String, Int>()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val type = s.optString("type")
            val d = s.optJSONArray("data") ?: continue
            if (d.length() > 0 && d.opt(0) is JSONArray) continue   // latlng pairs
            val vals = (0 until d.length()).map { j -> if (d.isNull(j)) null else d.optDouble(j).takeUnless { it.isNaN() } }
            val key = when (type) {
                "watts", "heartrate", "cadence", "velocity_smooth", "altitude", "fixed_altitude", "distance" -> type
                else -> LongRunMath.streamKind(type, if (s.isNull("name")) null else s.optString("name"))
            } ?: continue
            // Stryd's streams win over Garmin's (stance_time, GarminGCT) whatever order they come in
            val r = LongRunMath.streamRank(type)
            if (!m.containsKey(key) || r < (rank[key] ?: 9)) { m[key] = vals; rank[key] = r }
        }
        return LongRunMath.Streams(
            watts = m["watts"].orEmpty(), hr = m["heartrate"].orEmpty(), spm = m["cadence"].orEmpty().map { c -> c?.takeIf { it > 0 }?.times(2) },
            gctMs = LongRunMath.gctToMs(m["gct"].orEmpty()), formPower = m["formpower"].orEmpty(), vel = m["velocity_smooth"].orEmpty(),
            alt = m["fixed_altitude"] ?: m["altitude"].orEmpty(), dist = m["distance"].orEmpty(),
            formRatio = m["formratio"].orEmpty(), airPct = m["airpct"].orEmpty(),
        )
    }

    private fun JSONObject.putCmp(k: String, c: LongRunMath.Cmp?): JSONObject {
        if (c != null && c.first.isFinite() && c.last.isFinite()) put(k + "f", c.first).put(k + "l", c.last)
        return this
    }

    fun cmpOf(m: JSONObject, k: String): LongRunMath.Cmp? {
        val f = m.num(k + "f") ?: return null; val l = m.num(k + "l") ?: return null
        return LongRunMath.Cmp(f, l)
    }

    fun earlyLateOf(m: JSONObject) = LongRunMath.EarlyLate(m.num("hr"), cmpOf(m, "p"), cmpOf(m, "d"), cmpOf(m, "g"), cmpOf(m, "c"), cmpOf(m, "e"), cmpOf(m, "fr"), cmpOf(m, "ai"))

    /** Works out one run's stream numbers (fetching its streams) and caches them. Network. */
    fun compute(ctx: Context, creds: Credentials, id: String, kg: Double?): JSONObject {
        val s = parse(fetchStreams(creds, id))
        val el = LongRunMath.earlyLate(s, kg)
        val m = JSONObject().put("v", METRICS_V).put("at", System.currentTimeMillis())
        el.hrRef?.let { m.put("hr", it) }
        m.putCmp("p", el.powerAtHr).putCmp("d", el.duty).putCmp("g", el.gct).putCmp("c", el.cadence).putCmp("e", el.effectiveness).putCmp("fr", el.formRatio).putCmp("ai", el.air)
        if (kg != null && kg > 25) {
            m.put("kg", kg)
            LongRunMath.bestAfter(s.watts, kg, 0.0)?.let { m.put("b0", it) }
            LongRunMath.bestAfter(s.watts, kg, 10.0)?.let { m.put("b10", it) }
            LongRunMath.bestAfter(s.watts, kg, 20.0)?.let { m.put("b20", it) }
        }
        m.put("hasGct", s.gctMs.isNotEmpty()).put("hasPower", s.watts.isNotEmpty())
        putMetrics(ctx, id, m)
        DebugLog.decision(ctx, "long run $id: streams ${if (s.gctMs.isEmpty()) "without" else "with"} ground contact, duty drift ${el.dutyDrift}, late power ${el.latePowerPct}")
        return m
    }

    /** Computes up to [max] long runs from the last 8 weeks that aren't cached yet (oldest first). Network; returns how many it did. */
    fun backfill(ctx: Context, creds: Credentials, kg: Double?, max: Int = 10): Int {
        val cut = LocalDate.now().minusWeeks(8).toString()
        val todo = runs(ctx).filter { it.isLong && it.date >= cut && metricsFor(ctx, it.id) == null }.take(max)
        var n = 0
        for (r in todo) if (runCatching { compute(ctx, creds, r.id, kg) }.onFailure { DebugLog.error("long run ${r.id} streams", it) }.isSuccess) n++
        return n
    }

    // ---------------------------------------------------------------- report numbers

    fun valsOf(ctx: Context, r: RunRow, rpeOverride: Int? = null): LongRunMath.RunVals {
        val m = metricsFor(ctx, r.id)
        val el = m?.let { earlyLateOf(it) }
        return LongRunMath.RunVals(r.decoupling, el?.dutyDrift, el?.latePowerPct, r.gph, stomach(ctx, r.id), rpeOverride ?: r.rpe)
    }

    /** The long runs before [date] (oldest first), the pool the usual is taken from. */
    fun pastLong(ctx: Context, date: String, exceptId: String): List<RunRow> =
        runs(ctx).filter { it.isLong && it.id != exceptId && it.date <= date }.takeLast(LongRunMath.USUAL_N)

    /** The aim for a run on [date]: the gut-training step from the last long run before it that had carbs. */
    fun aimBefore(ctx: Context, date: String, exceptId: String): Int? {
        val prev = runs(ctx).filter { it.carbsPrompt && it.id != exceptId && it.date <= date && it.gph != null }.lastOrNull() ?: return null
        return LongRunMath.nextGph(prev.gph, stomach(ctx, prev.id))
    }

    // ---------------------------------------------------------------- phone-only notes

    fun stomach(ctx: Context, id: String): Int? = sp(ctx).getInt("stomach_$id", -1).takeIf { it >= 0 }
    fun setStomach(ctx: Context, id: String, v: Int?) { sp(ctx).edit().apply { if (v == null) remove("stomach_$id") else putInt("stomach_$id", v) }.apply() }

    fun skipped(ctx: Context, id: String): Boolean = sp(ctx).getBoolean("skip_$id", false)
    fun setSkipped(ctx: Context, id: String) { sp(ctx).edit().putBoolean("skip_$id", true).apply() }

    // ---------------------------------------------------------------- writes (only into empty fields, with Undo)

    /** [rec] when written; [existing] when intervals.icu already had a value (nothing was written). */
    data class WriteResult(val rec: FixLog.Rec?, val existing: String?)

    /** Empty means no value at all; for RPE, 0 counts as empty too (its scale is 1–10). */
    fun isEmptyField(o: JSONObject, field: String): Boolean {
        if (!o.has(field) || o.isNull(field)) return true
        if (field == "icu_rpe") return (o.num(field) ?: 0.0) <= 0
        return false
    }

    /**
     * Writes [field] = [value] on activity [id] only if intervals.icu has it empty, read again right before the write. Recorded in the
     * change log first (Undo puts the empty value back). Network.
     */
    fun writeIfEmpty(ctx: Context, creds: Credentials, id: String, date: String, field: String, value: Int, title: String): WriteResult {
        val api = GymIcu(creds)
        val cur = api.getActivity(id)
        if (!isEmptyField(cur, field)) return WriteResult(null, cur.opt(field).toString().removeSuffix(".0"))
        val before = JSONObject().put(field, if (cur.has(field) && !cur.isNull(field)) cur.get(field) else JSONObject.NULL)
        val rec = FixWrite.activity(ctx, api, id, date, FixLog.Why.AFTER_RUN, title, JSONObject().put(field, value), knownBefore = before)
        // the cached copies follow, so the pages show it without another read
        runCatching {
            WorkoutDetail.cached(ctx, id)?.let { raw -> raw.optJSONObject("a")?.put(field, value); WorkoutDetail.save(ctx, id, raw) }
            runs(ctx).firstOrNull { it.id == id }?.let { r ->
                mergeRuns(ctx, listOf(if (field == "icu_rpe") r.copy(rpe = value) else r.copy(carbs = value.toDouble())))
            }
        }
        return WriteResult(rec, null)
    }

    /** After Undo: the cached copies drop the value again. */
    fun forgetLocal(ctx: Context, id: String, field: String) {
        runCatching {
            WorkoutDetail.cached(ctx, id)?.let { raw -> raw.optJSONObject("a")?.put(field, JSONObject.NULL); WorkoutDetail.save(ctx, id, raw) }
            runs(ctx).firstOrNull { it.id == id }?.let { r -> mergeRuns(ctx, listOf(if (field == "icu_rpe") r.copy(rpe = null) else r.copy(carbs = null))) }
        }
    }

    /** The weight for W/kg and kJ/kg: intervals.icu's latest wellness weight in the cached snapshot. */
    fun weight(ctx: Context): Double? = Prefs.snapshot(ctx)?.weight?.takeIf { it > 25 }

    /** The CP the app already uses: your override, else intervals.icu's run FTP / CP, else the curve CP. */
    fun cp(ctx: Context): Double? = Prefs.cpOverride(ctx) ?: Prefs.snapshot(ctx)?.runFtp ?: Prefs.snapshot(ctx)?.curveCp

    // ---------------------------------------------------------------- Engine: intervals.icu power curves

    /** One 42-day 5-min point per week for the last 7 weeks (oldest first), from intervals.icu's power curves. Null pairs are left out. */
    fun fetchFiveMinWeekly(creds: Credentials, today: LocalDate = LocalDate.now()): List<Pair<String, Double>> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val ends = (6 downTo 0).map { today.minusWeeks(it.toLong()) }
        val spec = ends.joinToString(",") { "r.${it.minusDays(41)}.$it" }
        val text = IcuHttp.request(creds, "GET", "/athlete/$ath/power-curves?type=Run&curves=" + URLEncoder.encode(spec, "UTF-8"))
        val curves = parseCurves(text)
        if (curves.size != ends.size) {
            DebugLog.decision("engine: power curves gave ${curves.size} curves for ${ends.size} ranges; using the 42-day curve only")
            val now = parseCurves(IcuHttp.request(creds, "GET", "/athlete/$ath/power-curves?type=Run&curves=42d")).firstOrNull() ?: return emptyList()
            return listOfNotNull(LongRunMath.curveAt(now.first, now.second, 300)?.let { today.toString() to it })
        }
        return ends.indices.mapNotNull { i -> LongRunMath.curveAt(curves[i].first, curves[i].second, 300)?.let { ends[i].toString() to it } }
    }

    private fun parseCurves(text: String): List<Pair<List<Int>, List<Double>>> {
        val root = org.json.JSONTokener(text).nextValue()
        val list: List<JSONObject> = when (root) {
            is JSONObject -> root.optJSONArray("list")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } } ?: listOf(root)
            is JSONArray -> (0 until root.length()).mapNotNull { root.optJSONObject(it) }
            else -> emptyList()
        }
        return list.mapNotNull { cv ->
            val secs = cv.optJSONArray("secs") ?: return@mapNotNull null
            val w = cv.optJSONArray("watts") ?: cv.optJSONArray("values") ?: return@mapNotNull null
            (0 until secs.length()).map { secs.optInt(it) } to (0 until w.length()).map { w.optDouble(it) }
        }
    }

    fun saveEngine(ctx: Context, pts: List<Pair<String, Double>>) {
        sp(ctx).edit().putString("engine", JSONArray().apply { pts.forEach { put(JSONObject().put("d", it.first).put("w", it.second)) } }.toString())
            .putLong("engine_at", System.currentTimeMillis()).apply()
    }

    fun engine(ctx: Context): Pair<Long, List<Pair<String, Double>>> {
        val a = runCatching { JSONArray(sp(ctx).getString("engine", "[]")) }.getOrDefault(JSONArray())
        return sp(ctx).getLong("engine_at", 0L) to (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let { o -> o.optString("d") to o.optDouble("w") } }
    }
}

/**
 * The notification when a run syncs: the long-run report (90 min or more) with its key numbers, or the carbs prompt (75 min or more,
 * TT, race). Each run gets one notice. Actions open the prompt page (carbs, stomach, and RPE only when intervals.icu has none) and the
 * workout page. Android shows at most three buttons, so the g/h and RPE chips are on the page the notice opens.
 */
object LongRunNotify {
    const val REPORT_ID = 177
    const val ASK_ID = 178
    private fun sp(ctx: Context) = ctx.getSharedPreferences("long_run", Context.MODE_PRIVATE)

    /** The run the last notice asked about has its carbs and effort. */
    fun answered(ctx: Context): Boolean = LongRunStore.runs(ctx).firstOrNull { it.id == sp(ctx).getString("notice_run", null) }?.let { it.carbs != null && it.rpe != null } == true

    /** From the background refresh, at most every 20 min. Network; read only (one list read, and the streams of a new long run). */
    fun checkIfDue(ctx: Context) {
        val now = System.currentTimeMillis()
        if (now - sp(ctx).getLong("notify_checked", 0L) < 20 * 60_000L) return
        val creds = Prefs.credentials(ctx) ?: return
        sp(ctx).edit().putLong("notify_checked", now).apply()
        val today = LocalDate.now()
        // the background refresh's own activity list when it covers these days, else one read
        val acts = RefreshShared.activities(ctx, today.minusDays(1), today) ?: IcuApi(creds).fetchActivitiesRaw(today.minusDays(1), today)
        val fresh = acts.map { LongRunStore.rowOf(it) }.filter { LongRunMath.isRunType(it.type) && it.id.isNotBlank() }
        LongRunStore.mergeRuns(ctx, fresh)
        val seen = sp(ctx).getStringSet("notified", emptySet()).orEmpty()
        // first check after install: today's and yesterday's runs count as seen, so nothing old pops up
        if (!sp(ctx).getBoolean("notify_init", false)) {
            sp(ctx).edit().putBoolean("notify_init", true).putStringSet("notified", fresh.map { it.id }.toSet()).apply()
            return
        }
        val kg = LongRunStore.weight(ctx)
        val done = HashSet(seen)
        for (r in fresh.filter { it.id !in seen && (it.isLong || it.carbsPrompt) }) {
            done += r.id
            if (r.isLong) {
                if (LongRunStore.metricsFor(ctx, r.id) == null) runCatching { LongRunStore.compute(ctx, creds, r.id, kg) }.onFailure { DebugLog.error("long run ${r.id} streams", it) }
                runCatching { LongRunStore.backfill(ctx, creds, kg, max = 3) }
                val cur = LongRunStore.valsOf(ctx, r)
                val past = LongRunStore.pastLong(ctx, r.date, r.id).map { LongRunStore.valsOf(ctx, it) }
                val rows = LongRunMath.reportRows(cur, past, LongRunStore.aimBefore(ctx, r.date, r.id))
                val word = LongRunMath.dayWord(rows) ?: "report ready"
                val ask = listOfNotNull(if (r.carbs == null) "How much did you eat?" else null, if (r.rpe == null) "How hard did it feel?" else null)
                val text = listOf(LongRunMath.keyLine(cur).ifEmpty { "${Fmt.durSec(r.secs)} · tap for the report" }, ask.joinToString(" ")).filter { it.isNotBlank() }.joinToString("\n")
                post(ctx, REPORT_ID, "Long run: $word", text, r, ask.isNotEmpty())
            } else if (r.carbs == null && !LongRunStore.skipped(ctx, r.id)) {
                post(ctx, ASK_ID, "${Fmt.durSec(r.secs)} run · what did you eat?", "Log carbs and a stomach score" + (if (r.rpe == null) ", and how hard it felt" else ""), r, true)
            }
        }
        sp(ctx).edit().putStringSet("notified", done.toList().takeLast(200).toSet()).apply()
    }

    private fun post(ctx: Context, id: Int, title: String, text: String, r: LongRunStore.RunRow, askAction: Boolean) {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        if (!runCatching { PhaseStore.notifyAllowed(ctx, id) }.getOrDefault(true)) return
        val ch = Notifier.channelFor(id)
        Notifier.ensureChannels(ctx)
        fun pi(req: Int, i: Intent) = PendingIntent.getActivity(ctx, req, i.putExtra(NoticeOrder.EXTRA, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val workout = Intent(ctx, WorkoutActivity::class.java).putExtra(WorkoutActivity.EXTRA_ID, r.id).putExtra(WorkoutActivity.EXTRA_NAME, r.name)
        val log = LongRunActivity.intent(ctx, LongRunActivity.PAGE_LOG, r.id)
        val b = android.app.Notification.Builder(ctx, ch)
            .setSmallIcon(R.drawable.ic_notify).setContentTitle(title).setContentText(text)
            .setStyle(android.app.Notification.BigTextStyle().bigText(text))
            .setContentIntent(pi(id * 10, if (id == REPORT_ID) workout else log)).setAutoCancel(true)
        if (askAction) b.addAction(android.app.Notification.Action.Builder(null, "Carbs & RPE", pi(id * 10 + 1, log)).build())
        if (id == REPORT_ID) b.addAction(android.app.Notification.Action.Builder(null, "Report", pi(id * 10 + 2, Intent(workout))).build())
        if (!NoticeOrder.send(ctx, id, b)) return
        sp(ctx).edit().putString("notice_run", r.id).apply()
        NotifyLog.add(ctx, id, title, text, if (id == REPORT_ID) workout else log)
        DebugLog.decision(ctx, "long-run notice $id for ${r.id}: $title")
    }
}

/**
 * Wattson's fuel reminders (every 25 min on runs planned for 90 min or more), On by default. The switch is a small file in Wattson's
 * folder, because Wattson runs in its own process and never reads the app's settings.
 */
object WattsonFuel {
    private fun file(ctx: Context) = File(WattsonFiles.dir(ctx), "fuel.json")
    fun isOn(ctx: Context): Boolean = runCatching { JSONObject(file(ctx).readText()).optBoolean("on", true) }.getOrDefault(true)
    fun setOn(ctx: Context, on: Boolean) { runCatching { file(ctx).writeText(JSONObject().put("on", on).toString()) } }

    /** Planned length of the run Wattson starts with (sum of its steps). */
    fun plannedSec(start: WattsonStart): Int = start.plan?.steps?.sumOf { it.seconds } ?: 0

    const val LINE = "Fuel time. Take your carbs now."
}
