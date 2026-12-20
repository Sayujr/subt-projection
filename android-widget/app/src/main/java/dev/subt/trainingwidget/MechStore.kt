package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.time.LocalDate
import java.util.concurrent.Executors

/**
 * Which intervals.icu stream holds which Stryd metric (pure; unit-tested). Stryd's developer fields reach intervals.icu under its own
 * stream codes, so the names are matched loosely (case and punctuation ignored); Wattson's own chest estimates are never used here.
 */
object MechStreams {
    /** Asked for on every run: the standard streams, plus the likely names of Stryd's fields (unknown names just come back empty). */
    val STANDARD = listOf("time", "watts", "cadence", "velocity_smooth", "heartrate", "grade_smooth", "altitude", "distance")
    val GUESSES = listOf("StrydLSS", "StrydFormPower", "StrydImpactLoading", "GroundContactTime", "GroundTime", "StanceTime", "VerticalOscillation", "LegSpringStiffness", "FormPower", "ImpactLoadingRate")

    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /** The kind of Stryd metric a stream type is ("gct", "vo", "lss", "fp", "ilr"), or null. */
    fun kindOf(type: String): String? {
        val n = norm(type)
        if (n.startsWith("wattson")) return null
        return when {
            "formpower" in n -> "fp"
            "legspring" in n || "stiffness" in n || n.endsWith("lss") -> "lss"
            "impact" in n -> "ilr"
            ("verticaloscillation" in n || n == "vo" || n == "vosc") && "ratio" !in n -> "vo"
            ("groundcontact" in n || "groundtime" in n || "stancetime" in n || n == "gct") && "balance" !in n && "percent" !in n -> "gct"
            else -> null
        }
    }

    /** Stryd's own fields first; Garmin's native fields (snake_case, or named Garmin…) last. */
    private fun rank(t: String): Int = when {
        norm(t).contains("stryd") -> 0
        norm(t).contains("garmin") || t.contains('_') -> 2
        else -> 1
    }

    /** kind → stream type, preferring names that say Stryd. */
    fun match(types: List<String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (t in types.sortedBy { rank(it) }) { val k = kindOf(t) ?: continue; if (k !in out) out[k] = t }
        return out
    }

    /** Slope in % from altitude and distance, over ±5 samples (null where the distance moved under 5 m). */
    fun gradeFrom(alt: List<Double?>, dist: List<Double?>): List<Double?> = alt.indices.map { i ->
        val a = (i - 5).coerceAtLeast(0); val b = (i + 5).coerceAtMost(alt.size - 1)
        val h0 = alt.getOrNull(a); val h1 = alt.getOrNull(b); val d0 = dist.getOrNull(a); val d1 = dist.getOrNull(b)
        if (h0 == null || h1 == null || d0 == null || d1 == null || d1 - d0 < 5) null else ((h1 - h0) / (d1 - d0) * 100).coerceIn(-30.0, 30.0)
    }
}

/**
 * The Mechanics page's data on the phone: one small summary per run ([MechMath.Run]) in filesDir/mechanics.json, plus body weight by
 * day (intervals.icu wellness) and strength-session days. A sync lists recent activities and downloads the streams only of runs not
 * summarised yet; runs without Stryd data are remembered too, so they're not downloaded again.
 */
object MechStore {
    private const val FILE = "mechanics.json"
    private const val VERSION = 1
    /** How far back runs are fetched the first time (enough for 8 weekly scores, each against the 90 days before it). */
    const val FETCH_DAYS = 150L
    const val KEEP_DAYS = 200L

    class Data(
        val runs: List<MechMath.Run>, val weights: Map<String, Double>, val gymDays: List<String>, val streams: Map<String, String>,
        val seen: List<String>, val fetchedAt: Long,
    )

    @Volatile private var mem: Data? = null

    private fun file(ctx: Context) = File(ctx.filesDir, FILE)

    fun load(ctx: Context): Data? {
        mem?.let { return it }
        return runCatching { read(file(ctx).takeIf { it.exists() }?.readText() ?: return null) }
            .onFailure { DebugLog.error("mechanics: read cache", it) }.getOrNull()?.also { mem = it }
    }

    // ---------------------------------------------------------------- sync

    /** Brings the cache up to date (new runs only; [force] also redoes the last 2 days). Runs on a background thread. */
    fun sync(ctx: Context, creds: Credentials, force: Boolean = false, progress: (String) -> Unit = {}): Data {
        val today = LocalDate.now()
        val old = load(ctx)
        val runs = LinkedHashMap<String, MechMath.Run>()
        old?.runs?.forEach { runs[it.id] = it }
        if (force) runs.values.removeAll { it.date >= today.minusDays(2).toString() }
        var streams = old?.streams ?: emptyMap()
        var seen = old?.seen ?: emptyList()
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val start = today.minusDays(FETCH_DAYS)
        progress("Reading your runs…")
        val acts = JSONArray(IcuHttp.request(creds, "GET", "/athlete/$ath/activities?oldest=$start&newest=${today.plusDays(1)}")).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
        val gym = acts.filter { val t = it.optString("type"); t.contains("WeightTraining", true) || t.contains("Strength", true) }.map { it.optString("start_date_local").take(10) }
        val runActs = acts.filter { it.optString("type").contains("Run", true) && it.optString("id").isNotEmpty() && !it.has("_note") }
        val weights = HashMap<String, Double>(old?.weights ?: emptyMap())
        runCatching {
            val w = JSONArray(IcuHttp.request(creds, "GET", "/athlete/$ath/wellness?oldest=$start&newest=$today&cols=id,weight"))
            for (i in 0 until w.length()) { val o = w.optJSONObject(i) ?: continue; val kg = o.optDouble("weight"); if (!kg.isNaN() && kg > 25) weights[o.optString("id")] = kg }
        }.onFailure { if (it is AuthException) throw it }
        // Stream names: look at every stream of one recent run until Stryd's names are known
        if (streams.isEmpty() && (seen.isEmpty() || runActs.any { it.optString("id") !in runs })) {
            val pick = runActs.filter { it.optString("id") !in runs }.ifEmpty { runActs }
            for (a in pick.sortedByDescending { it.optString("start_date_local") }.take(1)) {
                val all = runCatching { JSONArray(IcuHttp.request(creds, "GET", "/activity/${enc(a.optString("id"))}/streams")) }.onFailure { if (it is AuthException) throw it }.getOrNull() ?: continue
                val types = (0 until all.length()).mapNotNull { all.optJSONObject(it)?.optString("type")?.takeIf { t -> t.isNotEmpty() } }
                seen = types
                val m = MechStreams.match(types)
                if (m.isNotEmpty()) { streams = m; runs.values.removeAll { !it.hasStryd }; break }
            }
        }
        val todo = runActs.filter { it.optString("id") !in runs }
        if (todo.isNotEmpty()) {
            val pool = Executors.newFixedThreadPool(3)
            try {
                var done = 0
                val futs = todo.map { a -> pool.submit<MechMath.Run?> {
                    runCatching { runOf(creds, a, streams, weights) }.getOrElse { e ->
                        if (e is AuthException) throw e
                        DebugLog.error("mechanics: run ${a.optString("id")}", e)
                        // intervals.icu won't give this run's streams (say, a Strava import): remember it without data, so it isn't asked again
                        if (e.message?.contains("HTTP 4") == true) MechMath.Run(a.optString("id"), a.optString("start_date_local").take(10), a.optString("name"), a.optInt("moving_time"), false) else null
                    }
                } }
                for (f in futs) {
                    val r = runCatching { f.get() }.getOrElse { e -> if (e.cause is AuthException) throw e.cause!!; null }
                    if (r != null) runs[r.id] = r
                    done++
                    if (done % 5 == 0 || done == todo.size) progress("Reading run streams $done of ${todo.size}…")
                }
            } finally { pool.shutdown() }
        }
        val keepFrom = today.minusDays(KEEP_DAYS).toString()
        val data = Data(runs.values.filter { it.date >= keepFrom }.sortedBy { it.date }, weights.filterKeys { it >= keepFrom }, gym, streams, seen, System.currentTimeMillis())
        runCatching { file(ctx).writeText(toJson(data).toString()) }.onFailure { DebugLog.error("mechanics: write cache", it) }
        mem = data
        return data
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** One run: its streams (the standard ones and the Stryd ones) boiled down. */
    private fun runOf(creds: Credentials, a: JSONObject, streams: Map<String, String>, weights: Map<String, Double>): MechMath.Run {
        val id = a.optString("id")
        val types = (MechStreams.STANDARD + streams.values + MechStreams.GUESSES).distinct().joinToString(",")
        val text = try { IcuHttp.request(creds, "GET", "/activity/${enc(id)}/streams?types=${enc(types)}") }
        catch (e: IOException) { if (e is AuthException || e is TooManyRequests) throw e; IcuHttp.request(creds, "GET", "/activity/${enc(id)}/streams") }
        val arr = JSONArray(text)
        val byType = HashMap<String, List<Double?>>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val d = o.optJSONArray("data") ?: continue
            byType[o.optString("type")] = (0 until d.length()).map { j -> if (d.isNull(j)) null else d.optDouble(j).takeUnless { it.isNaN() } }
        }
        val names = streams.ifEmpty { MechStreams.match(byType.keys.toList()) }.let { m -> if (m.isEmpty()) MechStreams.match(byType.keys.toList()) else m }
        fun s(t: String?) = t?.let { byType[it] } ?: emptyList()
        val treadmill = a.optBoolean("trainer") || a.optString("type").contains("Virtual", true) || a.optString("name").contains("treadmill", true)
        val grade = if (treadmill) emptyList() else s("grade_smooth").ifEmpty { MechStreams.gradeFrom(s("altitude"), s("distance")) }
        val st = MechMath.normalize(s("time"), s("watts"), s("cadence"), s("velocity_smooth"), grade,
            s(names["gct"]), s(names["vo"]), s(names["lss"]), s(names["fp"]), s(names["ilr"]), s("heartrate"))
        val date = a.optString("start_date_local").take(10)
        val gear = a.optJSONObject("gear")
        fun num(k: String) = if (a.has(k) && !a.isNull(k)) a.optDouble(k).takeUnless { it.isNaN() } else null
        val kg = weights.filterKeys { it <= date }.maxByOrNull { it.key }?.value
        return MechMath.summarize(id, date, a.optString("name"), (num("moving_time") ?: 0.0).toInt(), treadmill, st,
            gearId = gear?.optString("id")?.takeIf { it.isNotEmpty() } ?: a.optString("gear_id").takeIf { it.isNotEmpty() && it != "null" }
                ?: (if (gear == null) a.optString("gear").takeIf { it.isNotEmpty() && it != "null" && !it.startsWith("{") } else null),
            gearName = gear?.optString("name")?.takeIf { it.isNotEmpty() },
            gearKm = gear?.optDouble("distance")?.takeIf { !it.isNaN() && it > 0 }?.div(1000),
            ef = num("icu_efficiency_factor")?.takeIf { it > 0 }, kg = kg,
            cp = num("icu_ftp")?.takeIf { it > 50 }, distanceM = num("distance"))
    }

    // ---------------------------------------------------------------- JSON

    private fun aggJson(a: MechMath.Agg): JSONObject = JSONObject().put("s", JSONArray(a.sum.map { Math.round(it * 100) / 100.0 })).put("t", JSONArray(a.secs.map { Math.round(it * 10) / 10.0 }))

    private fun aggOf(o: JSONObject?): MechMath.Agg? {
        o ?: return null
        val s = o.optJSONArray("s") ?: return null; val t = o.optJSONArray("t") ?: return null
        val n = MechMath.M.entries.size
        return MechMath.Agg(DoubleArray(n) { s.optDouble(it, 0.0) }, DoubleArray(n) { t.optDouble(it, 0.0) })
    }

    private fun mapJson(m: Map<Int, MechMath.Agg>) = JSONObject().apply { for ((k, v) in m) put(k.toString(), aggJson(v)) }
    private fun aggMap(o: JSONObject?): Map<Int, MechMath.Agg> {
        o ?: return emptyMap()
        val out = HashMap<Int, MechMath.Agg>()
        for (k in o.keys()) { val i = k.toIntOrNull() ?: continue; aggOf(o.optJSONObject(k))?.let { out[i] = it } }
        return out
    }

    private fun toJson(d: Data): JSONObject {
        val arr = JSONArray()
        for (r in d.runs) arr.put(JSONObject().put("id", r.id).put("d", r.date).put("n", r.name).put("secs", r.secs).put("tm", r.treadmill)
            .putOpt("gi", r.gearId).putOpt("gn", r.gearName).putOpt("gk", r.gearKm).putOpt("ef", r.ef).putOpt("kg", r.kg).putOpt("cp", r.cp)
            .put("b", mapJson(r.bins)).put("sl", mapJson(r.slopes)).putOpt("e", r.early?.let { aggJson(it) }).putOpt("l", r.late?.let { aggJson(it) })
            .put("gm", JSONArray(r.gctMin.map { it?.let { v -> Math.round(v * 10) / 10.0 } ?: JSONObject.NULL })).putOpt("slip", r.slipMin)
            .put("str", r.strides).put("st", r.hasStryd).putOpt("dist", r.distanceM))
        return JSONObject().put("v", VERSION).put("runs", arr).put("w", JSONObject().apply { for ((k, v) in d.weights) put(k, v) }).put("gym", JSONArray(d.gymDays))
            .put("names", JSONObject().apply { for ((k, v) in d.streams) put(k, v) }).put("seen", JSONArray(d.seen)).put("at", d.fetchedAt)
    }

    private fun read(text: String): Data? {
        val o = JSONObject(text)
        if (o.optInt("v") != VERSION) return null
        val arr = o.optJSONArray("runs") ?: JSONArray()
        fun JSONObject.num(k: String) = if (has(k) && !isNull(k)) optDouble(k).takeUnless { it.isNaN() } else null
        val runs = (0 until arr.length()).mapNotNull { i ->
            val r = arr.optJSONObject(i) ?: return@mapNotNull null
            val gm = r.optJSONArray("gm")
            MechMath.Run(r.optString("id"), r.optString("d"), r.optString("n"), r.optInt("secs"), r.optBoolean("tm"),
                r.optString("gi").takeIf { r.has("gi") && it.isNotEmpty() }, r.optString("gn").takeIf { r.has("gn") && it.isNotEmpty() }, r.num("gk"),
                r.num("ef"), r.num("kg"), r.num("cp"), aggMap(r.optJSONObject("b")), aggMap(r.optJSONObject("sl")), aggOf(r.optJSONObject("e")), aggOf(r.optJSONObject("l")),
                (0 until (gm?.length() ?: 0)).map { j -> if (gm!!.isNull(j)) null else gm.optDouble(j).takeUnless { it.isNaN() } },
                if (r.has("slip") && !r.isNull("slip")) r.optInt("slip") else null, r.optInt("str"), r.optBoolean("st"), r.num("dist"))
        }.filter { it.id.isNotEmpty() }
        val w = o.optJSONObject("w") ?: JSONObject()
        val weights = HashMap<String, Double>(); for (k in w.keys()) w.optDouble(k).takeUnless { it.isNaN() }?.let { weights[k] = it }
        val g = o.optJSONArray("gym") ?: JSONArray()
        val n = o.optJSONObject("names") ?: JSONObject()
        val names = HashMap<String, String>(); for (k in n.keys()) names[k] = n.optString(k)
        val seen = o.optJSONArray("seen") ?: JSONArray()
        return Data(runs, weights, (0 until g.length()).map { g.optString(it) }, names, (0 until seen.length()).map { seen.optString(it) }, o.optLong("at"))
    }

    // ---------------------------------------------------------------- goal

    private fun sp(ctx: Context) = ctx.getSharedPreferences("mechanics", Context.MODE_PRIVATE)

    fun goal(ctx: Context): MechMath.Goal? = runCatching {
        val p = sp(ctx); val m = p.getString("goal_metric", null) ?: return null
        MechMath.Goal(m, p.getFloat("goal_start", 0f).toDouble(), p.getFloat("goal_target", 0f).toDouble(),
            LocalDate.parse(p.getString("goal_from", null)), LocalDate.parse(p.getString("goal_by", null)))
    }.getOrNull()

    fun setGoal(ctx: Context, g: MechMath.Goal?) {
        val e = sp(ctx).edit()
        if (g == null) e.remove("goal_metric").remove("goal_start").remove("goal_target").remove("goal_from").remove("goal_by")
        else e.putString("goal_metric", g.metric).putFloat("goal_start", g.start.toFloat()).putFloat("goal_target", g.target.toFloat())
            .putString("goal_from", g.startDate.toString()).putString("goal_by", g.by.toString())
        e.apply()
    }

    /** Which Trends rows are open (by attribute name). */
    fun openRows(ctx: Context): Set<String> = sp(ctx).getStringSet("open_rows", null) ?: emptySet()
    fun setOpenRows(ctx: Context, v: Set<String>) = sp(ctx).edit().putStringSet("open_rows", HashSet(v)).apply()
}
