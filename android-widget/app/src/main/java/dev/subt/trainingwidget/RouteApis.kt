package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import java.net.URLEncoder

/**
 * The route finder's outside calls, each optional except OpenStreetMap: Overpass (no key, fair use, a generic User-Agent, falls back to a
 * second server), Strava (read-only segment explore + details, your own API app, OAuth on the phone) and OpenRouteService (your key).
 * Only bounding boxes or coordinates rounded to 3 decimals are ever sent ([RouteReq]); keys go in headers or POST bodies, never in a URL,
 * and never into a log.
 */
object RouteApis {
    class HttpResp(val code: Int, val body: String)

    private fun http(url: String, method: String = "GET", body: String? = null, contentType: String? = null, headers: Map<String, String> = emptyMap(),
                     connectMs: Int = 15_000, readMs: Int = 30_000): HttpResp {
        val conn = Net.open(URL(url))
        try {
            conn.connectTimeout = connectMs
            conn.readTimeout = readMs
            conn.requestMethod = method
            conn.setRequestProperty("User-Agent", RouteReq.USER_AGENT)
            conn.setRequestProperty("Accept", "application/json")
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            if (body != null) {
                conn.doOutput = true
                if (contentType != null) conn.setRequestProperty("Content-Type", contentType)
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            DebugLog.net(conn, code)
            val s = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            return HttpResp(code, s)
        } finally { conn.disconnect() }
    }

    private fun form(vararg kv: Pair<String, String>) = kv.joinToString("&") { (k, v) -> URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8") }

    /** Police reports a city publishes, for a whole map square ([Incidents.url]); no key. */
    fun incidents(url: String): String {
        val r = http(url)
        if (r.code != 200) throw IOException("incident data answered ${r.code}")
        return r.body
    }

    // ================================================================ Overpass (OpenStreetMap)

    /** Thrown when no map data server answered in time; [message] is shown on the screen. */
    class MapDataException(message: String, cause: Throwable? = null) : IOException(message, cause)

    /**
     * Runs an Overpass query (POST) on the main server, then the fallbacks ([RouteReq.OVERPASS_SERVERS]). Each try has a short client
     * timeout (the query itself is limited to [RouteReq.OVERPASS_TIMEOUT_S] s on the server), and the whole fetch stops at [deadlineMs]:
     * it always ends, with the data or a [MapDataException]. A busy server (429 / 504) moves straight on to the next. Blocking.
     */
    fun overpass(query: String, deadlineMs: Long = 75_000L): String {
        val t0 = System.currentTimeMillis()
        var last: Exception? = null
        var busy = false
        for (server in RouteReq.OVERPASS_SERVERS) {
            val left = deadlineMs - (System.currentTimeMillis() - t0)
            if (left < 5_000) break
            try {
                val r = http(server, "POST", form("data" to query), "application/x-www-form-urlencoded",
                    connectMs = 6_000, readMs = minOf((RouteReq.OVERPASS_TIMEOUT_S + 8) * 1000L, left).toInt())
                if (r.code == 200 && r.body.trimStart().startsWith("{")) {
                    // Overpass answers 200 with a "remark" when the query ran out of time or memory: treat as a failure
                    val remark = runCatching { JSONObject(r.body).optString("remark") }.getOrDefault("")
                    if (remark.contains("runtime error", true) || remark.contains("timed out", true) || remark.contains("out of memory", true)) {
                        last = IOException("map data server gave up (${remark.take(60)})"); busy = true
                        DebugLog.log(null, "NET", "routes: overpass remark from ${java.net.URL(server).host}: ${remark.take(120)}")
                        continue
                    }
                    return r.body
                }
                if (r.code == 429 || r.code == 504 || r.code == 503) busy = true
                last = IOException("map data server answered ${r.code}")
                DebugLog.log(null, "NET", "routes: overpass ${java.net.URL(server).host} answered ${r.code}")
            } catch (e: Exception) { last = e; DebugLog.netError(server, e) }
        }
        val secs = (System.currentTimeMillis() - t0) / 1000
        throw MapDataException(
            if (busy) "The map data servers are busy right now (tried ${RouteReq.OVERPASS_SERVERS.size}, ${secs}s). Try again in a minute."
            else "Couldn't reach the map data servers (${last?.javaClass?.simpleName ?: "no answer"}, ${secs}s). Check the connection and try again.", last)
    }

    private fun tags(o: JSONObject?): Map<String, String> {
        if (o == null) return emptyMap()
        val m = HashMap<String, String>()
        for (k in o.keys()) m[k] = o.optString(k)
        return m
    }

    private fun isAreaTags(t: Map<String, String>): Boolean =
        t.containsKey("building") || t["natural"] in setOf("water", "wood") || t["landuse"] in setOf("forest", "reservoir", "basin") ||
            t["leisure"] in setOf("park", "nature_reserve", "garden") || t["waterway"] == "riverbank"

    /** Overpass JSON (out body geom) → nodes with tags, ways with geometry, and areas (closed ways and multipolygon outer rings). */
    fun parse(json: String): Osm.Data {
        val els = JSONObject(json).optJSONArray("elements") ?: JSONArray()
        val nodes = ArrayList<Osm.Node>(); val ways = ArrayList<Osm.Way>(); val areas = ArrayList<Osm.Area>()
        for (i in 0 until els.length()) {
            val e = els.optJSONObject(i) ?: continue
            val t = tags(e.optJSONObject("tags"))
            when (e.optString("type")) {
                "node" -> if (t.isNotEmpty() && e.has("lat")) nodes += Osm.Node(e.getLong("id"), e.getDouble("lat"), e.getDouble("lon"), t)
                "way" -> {
                    val g = e.optJSONArray("geometry") ?: continue
                    val ids = e.optJSONArray("nodes")
                    val la = ArrayList<Double>(); val lo = ArrayList<Double>(); val id = ArrayList<Long>()
                    for (k in 0 until g.length()) {
                        val p = g.optJSONObject(k) ?: continue      // a node outside the box can come back as null
                        la += p.getDouble("lat"); lo += p.getDouble("lon"); id += ids?.optLong(k) ?: (-(e.getLong("id") * 10_000 + k))
                    }
                    if (la.size < 2) continue
                    val closed = id.size > 3 && id.first() == id.last()
                    if (closed && isAreaTags(t) && t["highway"] == null) areas += Osm.Area(e.getLong("id"), listOf(la.toDoubleArray() to lo.toDoubleArray()), t)
                    else ways += Osm.Way(e.getLong("id"), id.toLongArray(), la.toDoubleArray(), lo.toDoubleArray(), t)
                }
                "relation" -> {
                    if (!isAreaTags(t)) continue
                    val mem = e.optJSONArray("members") ?: continue
                    val parts = ArrayList<List<Pair<Double, Double>>>()
                    for (k in 0 until mem.length()) {
                        val m = mem.optJSONObject(k) ?: continue
                        if (m.optString("type") != "way" || m.optString("role") == "inner") continue
                        val g = m.optJSONArray("geometry") ?: continue
                        val pts = (0 until g.length()).mapNotNull { j -> g.optJSONObject(j)?.let { it.getDouble("lat") to it.getDouble("lon") } }
                        if (pts.size >= 2) parts += pts
                    }
                    val rings = rings(parts).filter { it.size >= 4 }
                    if (rings.isNotEmpty()) areas += Osm.Area(e.getLong("id"), rings.map { r -> r.map { it.first }.toDoubleArray() to r.map { it.second }.toDoubleArray() }, t)
                }
            }
        }
        return Osm.Data(nodes, ways, areas)
    }

    /** Joins member ways end to end into closed rings (open leftovers are closed as they are). */
    internal fun rings(parts: List<List<Pair<Double, Double>>>): List<List<Pair<Double, Double>>> {
        fun same(a: Pair<Double, Double>, b: Pair<Double, Double>) = Math.abs(a.first - b.first) < 1e-7 && Math.abs(a.second - b.second) < 1e-7
        val left = parts.toMutableList()
        val out = ArrayList<List<Pair<Double, Double>>>()
        while (left.isNotEmpty()) {
            val ring = left.removeAt(0).toMutableList()
            var grew = true
            while (!same(ring.first(), ring.last()) && grew) {
                grew = false
                val it = left.iterator()
                while (it.hasNext()) {
                    val p = it.next()
                    when {
                        same(ring.last(), p.first()) -> { ring += p.drop(1); it.remove(); grew = true }
                        same(ring.last(), p.last()) -> { ring += p.reversed().drop(1); it.remove(); grew = true }
                        same(ring.first(), p.last()) -> { ring.addAll(0, p.dropLast(1)); it.remove(); grew = true }
                        same(ring.first(), p.first()) -> { ring.addAll(0, p.reversed().dropLast(1)); it.remove(); grew = true }
                    }
                    if (grew) break
                }
            }
            out += ring
        }
        return out
    }

    // ================================================================ Strava (optional, read-only)

    private const val K_EXP = "strava_exp"
    private const val K_STATE = "strava_state"
    private const val K_CALLS = "strava_calls"

    fun stravaConfigured(ctx: Context) = RouteKeys.has(ctx, RouteKeys.STRAVA_ID) && RouteKeys.has(ctx, RouteKeys.STRAVA_SECRET)
    fun stravaConnected(ctx: Context) = stravaConfigured(ctx) && RouteKeys.has(ctx, RouteKeys.STRAVA_REFRESH)

    /** The authorize URL, with a fresh state remembered for the callback. */
    fun stravaAuthStart(ctx: Context): String? {
        val id = RouteKeys.load(ctx, RouteKeys.STRAVA_ID) ?: return null
        val state = java.util.UUID.randomUUID().toString().replace("-", "").take(16)
        RouteKeys.putStr(ctx, K_STATE, state)
        return RGeo.stravaAuthUrl(id, state)
    }

    /** The callback: checks the state, exchanges the code for tokens. Blocking. Returns a message. */
    fun stravaFinish(ctx: Context, code: String?, state: String?, error: String?): String {
        if (error != null) return "Strava: not connected (${error.take(40)})"
        val want = RouteKeys.getStr(ctx, K_STATE)
        RouteKeys.putStr(ctx, K_STATE, null)
        if (code.isNullOrBlank() || want == null || state != want) return "Strava: that sign-in didn't match; try Connect again"
        val id = RouteKeys.load(ctx, RouteKeys.STRAVA_ID) ?: return "Strava: Client ID missing"
        val sec = RouteKeys.load(ctx, RouteKeys.STRAVA_SECRET) ?: return "Strava: Client Secret missing"
        if (!rateOk(ctx)) return "Strava: too many requests just now; try again in 15 minutes"
        val r = http(RouteReq.STRAVA_TOKEN, "POST", form("client_id" to id, "client_secret" to sec, "code" to code, "grant_type" to "authorization_code"),
            "application/x-www-form-urlencoded")
        countCall(ctx)
        if (r.code != 200) return "Strava: sign-in failed (${r.code})"
        saveTokens(ctx, JSONObject(r.body))
        return "Strava connected (read-only)"
    }

    private fun saveTokens(ctx: Context, o: JSONObject) {
        o.optString("access_token").takeIf { it.isNotBlank() }?.let { RouteKeys.save(ctx, RouteKeys.STRAVA_ACCESS, it) }
        o.optString("refresh_token").takeIf { it.isNotBlank() }?.let { RouteKeys.save(ctx, RouteKeys.STRAVA_REFRESH, it) }
        RouteKeys.putLong(ctx, K_EXP, o.optLong("expires_at", 0L))
    }

    fun stravaDisconnect(ctx: Context) {
        RouteKeys.remove(ctx, RouteKeys.STRAVA_ACCESS); RouteKeys.remove(ctx, RouteKeys.STRAVA_REFRESH); RouteKeys.putLong(ctx, K_EXP, 0L)
    }

    /** A valid access token, refreshed when it expires within 5 minutes; null when not connected. Blocking. */
    fun stravaToken(ctx: Context): String? {
        if (!stravaConnected(ctx)) return null
        val exp = RouteKeys.getLong(ctx, K_EXP)
        val access = RouteKeys.load(ctx, RouteKeys.STRAVA_ACCESS)
        if (access != null && StravaCore.fresh(exp, System.currentTimeMillis() / 1000)) return access
        val id = RouteKeys.load(ctx, RouteKeys.STRAVA_ID) ?: return null
        val sec = RouteKeys.load(ctx, RouteKeys.STRAVA_SECRET) ?: return null
        val ref = RouteKeys.load(ctx, RouteKeys.STRAVA_REFRESH) ?: return null
        if (!rateOk(ctx)) return null
        val r = http(RouteReq.STRAVA_TOKEN, "POST", form("client_id" to id, "client_secret" to sec, "grant_type" to "refresh_token", "refresh_token" to ref),
            "application/x-www-form-urlencoded")
        countCall(ctx)
        if (r.code == 400 || r.code == 401) { stravaDisconnect(ctx); return null }
        if (r.code != 200) return null
        saveTokens(ctx, JSONObject(r.body))
        return RouteKeys.load(ctx, RouteKeys.STRAVA_ACCESS)
    }

    /** Calls in the last 15 minutes and today; kept far under Strava's 100 / 15 min and 1,000 / day. */
    private fun calls(ctx: Context): List<Long> = RouteKeys.getStr(ctx, K_CALLS)?.split(',')?.mapNotNull { it.toLongOrNull() }.orEmpty()

    @Synchronized fun countCall(ctx: Context) {
        val now = System.currentTimeMillis()
        val keep = calls(ctx).filter { now - it < 86_400_000L } + now
        RouteKeys.putStr(ctx, K_CALLS, keep.takeLast(1000).joinToString(","))
    }

    fun rateOk(ctx: Context): Boolean {
        val now = System.currentTimeMillis()
        val c = calls(ctx)
        return c.count { now - it < 15 * 60_000L } < 60 && c.count { now - it < 86_400_000L } < 600
    }

    /**
     * Running segments in [area] with their athlete counts: explore (the box, in quarters when it is large) and up to 15 segment details,
     * the nearest [near] first. Cached 14 days per area and per segment. Null when not connected or nothing could be read.
     */
    fun stravaSegments(ctx: Context, area: RGeo.BBox, near: List<LL>): List<RouteFinder.Segment>? {
        if (!stravaConnected(ctx)) return null
        val box = area.outward(2)
        val key = "strava_explore|" + box.key
        val explored: JSONArray = RouteStore.cacheGet(ctx, key)?.let { JSONArray(it) } ?: run {
            val token = stravaToken(ctx) ?: return null
            val big = RGeo.dist(box.s, box.w, box.n, box.e) > 6000
            val all = JSONArray(); val seen = HashSet<Long>()
            for (b in if (big) box.quarters() else listOf(box)) {
                if (!rateOk(ctx)) break
                val r = http(RouteReq.stravaExplore(b), headers = mapOf("Authorization" to "Bearer $token"))
                countCall(ctx)
                if (r.code == 401) { stravaDisconnect(ctx); return null }
                if (r.code != 200) continue
                val segs = JSONObject(r.body).optJSONArray("segments") ?: continue
                for (i in 0 until segs.length()) { val s = segs.getJSONObject(i); if (seen.add(s.getLong("id"))) all.put(s) }
            }
            RouteStore.cachePut(ctx, key, all.toString())
            all
        }
        val list = (0 until explored.length()).map { explored.getJSONObject(it) }
        fun distTo(s: JSONObject): Double {
            val st = s.optJSONArray("start_latlng") ?: return Double.MAX_VALUE
            val la = st.optDouble(0); val lo = st.optDouble(1)
            return near.minOfOrNull { RGeo.dist(la, lo, it.lat, it.lon) } ?: 0.0
        }
        val out = ArrayList<RouteFinder.Segment>()
        for ((i, s) in list.sortedBy { distTo(it) }.withIndex()) {
            val id = s.getLong("id")
            val pts = RGeo.decodePolyline(s.optString("points")).map { LL(it.first, it.second) }
            var athletes = 0; var efforts = 0
            if (i < 15) {
                val dk = "strava_seg|$id"
                val det = RouteStore.cacheGet(ctx, dk)?.let { JSONObject(it) } ?: run {
                    val token = stravaToken(ctx)
                    if (token == null || !rateOk(ctx)) null else {
                        val r = http(RouteReq.stravaSegment(id), headers = mapOf("Authorization" to "Bearer $token"))
                        countCall(ctx)
                        if (r.code == 200) JSONObject(r.body).let { o -> JSONObject().put("a", o.optInt("athlete_count")).put("e", o.optInt("effort_count")) }
                            .also { RouteStore.cachePut(ctx, dk, it.toString()) } else null
                    }
                }
                athletes = det?.optInt("a") ?: 0; efforts = det?.optInt("e") ?: 0
            }
            out += RouteFinder.Segment(id, s.optString("name"), pts, athletes, efforts)
        }
        return out
    }

    // ================================================================ OpenRouteService (optional)

    class Directions(val meters: Double, val seconds: Double, val path: List<LL>)

    private const val K_ORS_DAY = "ors_day"

    /** Free plan: 2,000 directions a day, 40 a minute; the app stays under 300 a day. */
    private fun orsOk(ctx: Context): Boolean {
        val today = java.time.LocalDate.now().toString()
        val (d, n) = (RouteKeys.getStr(ctx, K_ORS_DAY) ?: "").split('|').let { (it.getOrNull(0) ?: "") to (it.getOrNull(1)?.toIntOrNull() ?: 0) }
        return d != today || n < 300
    }

    /** After a refusal nothing is asked for a while: a key or address problem for a day, too many requests for an hour, a busy server for 15 minutes. */
    internal fun orsPauseMin(code: Int): Long = when (code) { 401, 403, 410 -> 24 * 60L; 429 -> 60L; in 500..599 -> 15L; else -> 0L }

    private const val K_ORS_PAUSE = "ors_pause"
    /** Kept with the address, so a new one is tried at once. */
    private fun orsPaused(ctx: Context): Boolean = (RouteKeys.getStr(ctx, K_ORS_PAUSE) ?: "").split('|').let { it.getOrNull(0) == RouteReq.ORS && (it.getOrNull(1)?.toLongOrNull() ?: 0L) > System.currentTimeMillis() }

    private fun orsCount(ctx: Context) {
        val today = java.time.LocalDate.now().toString()
        val (d, n) = (RouteKeys.getStr(ctx, K_ORS_DAY) ?: "").split('|').let { (it.getOrNull(0) ?: "") to (it.getOrNull(1)?.toIntOrNull() ?: 0) }
        RouteKeys.putStr(ctx, K_ORS_DAY, "$today|${if (d == today) n + 1 else 1}")
    }

    /** Walking (green and quiet) or driving directions between two points rounded to 3 decimals; cached 14 days. Null without a key, or with [net] off and nothing cached. */
    fun ors(ctx: Context, from: LL, to: LL, foot: Boolean, net: Boolean = true): Directions? {
        val key = RouteKeys.load(ctx, RouteKeys.ORS) ?: return null
        val body = RouteReq.orsBody(from, to, foot)
        val ck = "ors|" + RouteReq.orsUrl(foot) + "|" + body
        val text = RouteStore.cacheGet(ctx, ck) ?: run {
            if (!net || orsPaused(ctx) || !orsOk(ctx)) return null
            val r = http(RouteReq.orsUrl(foot), "POST", body, "application/json", mapOf("Authorization" to key, "Accept" to "application/json, application/geo+json"))
            orsCount(ctx)
            if (r.code != 200) {
                orsPauseMin(r.code).takeIf { it > 0 }?.let { m ->
                    RouteKeys.putStr(ctx, K_ORS_PAUSE, "${RouteReq.ORS}|${System.currentTimeMillis() + m * 60_000L}")
                    DebugLog.decision(ctx, "openrouteservice answered ${r.code}: not asked again for $m min, drive times are estimates until then")
                }
                return null
            }
            RouteStore.cachePut(ctx, ck, r.body)
            r.body
        }
        return runCatching {
            val f = JSONObject(text).getJSONArray("features").getJSONObject(0)
            val sum = f.getJSONObject("properties").getJSONObject("summary")
            val c = f.getJSONObject("geometry").getJSONArray("coordinates")
            Directions(sum.optDouble("distance", 0.0), sum.optDouble("duration", 0.0), (0 until c.length()).map { val p = c.getJSONArray(it); LL(p.getDouble(1), p.getDouble(0)) })
        }.getOrNull()
    }
}
