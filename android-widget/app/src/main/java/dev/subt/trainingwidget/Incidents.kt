package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.floor
import kotlin.math.hypot

/**
 * What the police reported near a route after dark: robberies, serious assaults and killings outside the home, 18:00 to 06:00, over about
 * the last 100 days, where a city publishes them with a place: Los Angeles (LAPD, data.lacity.org) and Philadelphia (police department,
 * phl.carto.com; its data doesn't say which were at home, so those count too and the line says so). Only whole map squares of about
 * 5 km are asked for, never a route or where you stay. Few reports never mean "safe", and a place without data says so.
 */
object Incidents {
    const val DAYS = 100L
    /** How near a report counts, metres: about a block. */
    const val NEAR_M = 150.0
    /** A stretch without any report of any kind (thefts and all) within this isn't covered by the data. */
    private const val COVER_M = 400.0
    private const val TILE = 0.05
    private const val MAX_TILES = 12
    private const val KEEP_MS = 3 * 86_400_000L

    /** A box round each city. Towns inside it with their own police have no reports in the data: [Near.covered] catches those. */
    enum class City(val box: RGeo.BBox, val homes: Boolean) {
        LA(RGeo.BBox(33.70, -118.67, 34.34, -118.15), false),
        PHILADELPHIA(RGeo.BBox(39.86, -75.29, 40.14, -74.95), true),
    }

    fun city(line: List<LL>): City? = City.entries.firstOrNull { c -> line.any { c.box.contains(it.lat, it.lon) } }

    /** One block: every report of any kind there [all], and the ones that count after dark [dark]. */
    class Block(val lat: Double, val lon: Double, val all: Int, val dark: Int)

    class Data(val from: LocalDate, val to: LocalDate, val blocks: List<Block>, val homes: Boolean = false)

    /** [count] reports within [NEAR_M]; [covered] the part of the route the data covers (0..1); [worstM] metres along it where most are. */
    class Near(val count: Int, val covered: Double, val worstM: Double?, val from: LocalDate, val to: LocalDate, val homes: Boolean = false,
               /** The line starts where you stay (the way to the path is counted too), so [worstM] is from your start. */
               val door: Boolean = false)

    /** The map squares a route touches (south-west corners in steps of [TILE]), or none outside the city or for a very large area. */
    fun tiles(line: List<LL>): List<Pair<Int, Int>> {
        val pad = 0.004
        val box = city(line)?.box ?: return emptyList()
        val out = LinkedHashSet<Pair<Int, Int>>()
        for (p in line) {
            if (!box.contains(p.lat, p.lon)) continue
            for (a in listOf(-pad, pad)) for (b in listOf(-pad, pad)) out += floor((p.lat + a) / TILE).toInt() to floor((p.lon + b) / TILE).toInt()
        }
        return if (out.size > MAX_TILES) emptyList() else out.toList()
    }

    fun url(t: Pair<Int, Int>, since: LocalDate, city: City = City.LA): String = if (city == City.LA) urlLa(t, since) else urlPhila(t, since)

    /** The same columns as Los Angeles, so [parse] reads both; the hour is the city's local time. */
    private fun urlPhila(t: Pair<Int, Int>, since: LocalDate): String {
        fun f(v: Double) = String.format(Locale.US, "%.2f", v)
        val s = t.first * TILE; val w = t.second * TILE
        val q = "select round(point_y::numeric,4) hndrdth_lat, round(point_x::numeric,4) hndrdth_lon, count(distinct dc_key) n, " +
            "count(distinct case when text_general_code in ('Robbery Firearm','Robbery No Firearm','Aggravated Assault Firearm','Aggravated Assault No Firearm','Homicide - Criminal') " +
            "and (hour >= 18 or hour < 6) then dc_key end) s, max(dispatch_date) d from incidents_part1_part2 " +
            "where point_y >= ${f(s)} and point_y < ${f(s + TILE)} and point_x >= ${f(w)} and point_x < ${f(w + TILE)} and dispatch_date >= '$since' group by 1,2"
        return "https://phl.carto.com/api/v2/sql?q=" + URLEncoder.encode(q, "UTF-8")
    }

    private fun urlLa(t: Pair<Int, Int>, since: LocalDate): String {
        fun f(v: Double) = String.format(Locale.US, "%.2f", v)
        val s = t.first * TILE; val w = t.second * TILE
        val home = "premis_desc like '%Residence%' or premis_desc like '%Apartment%' or premis_desc like '%Home%' or premis_desc like '%Residential%' or premis_desc like '%Dwelling%' or premis_desc like '%Housing%'"
        val counts = "nibr_code in('120','13A','09A') and domestic_violence_crime='No' and (time_occ>='1800' or time_occ<'0600') and not(premis_desc is not null and ($home))"
        val q = listOf(
            "\$select" to "hndrdth_lat,hndrdth_lon,count(distinct caseno) as n,count(distinct case($counts,caseno)) as s,max(date_occ) as d",
            "\$where" to "hndrdth_lat>=${f(s)} and hndrdth_lat<${f(s + TILE)} and hndrdth_lon>=${f(w)} and hndrdth_lon<${f(w + TILE)} and date_occ>='$since'",
            "\$group" to "hndrdth_lat,hndrdth_lon", "\$limit" to "20000",
        )
        return "https://data.lacity.org/resource/k7nn-b2ep.json?" + q.joinToString("&") { (k, v) -> URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8") }
    }

    /** A list of rows (Los Angeles), or an object with "rows" (Philadelphia). */
    fun parse(json: String, since: LocalDate, homes: Boolean = false): Data {
        val a = if (json.trimStart().startsWith("{")) JSONObject(json).getJSONArray("rows") else JSONArray(json)
        val b = ArrayList<Block>()
        var last = since
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            val la = o.optString("hndrdth_lat").toDoubleOrNull() ?: continue
            val lo = o.optString("hndrdth_lon").toDoubleOrNull() ?: continue
            b += Block(la, lo, o.optString("n").toIntOrNull() ?: 0, o.optString("s").toIntOrNull() ?: 0)
            runCatching { LocalDate.parse(o.optString("d").take(10)) }.getOrNull()?.let { if (it > last) last = it }
        }
        return Data(since, last, b, homes)
    }

    fun join(l: List<Data>): Data? = if (l.isEmpty()) null else Data(l.minOf { it.from }, l.maxOf { it.to }, l.flatMap { it.blocks }, l.any { it.homes })

    /** The reports along [line], each block once, however often the route passes it. */
    fun near(d: Data, line: List<LL>, door: Boolean = false): Near? {
        if (line.isEmpty()) return null
        val p = RGeo.Proj(line[0].lat, line[0].lon)
        val pts = ArrayList<DoubleArray>()   // x, y, metres along
        var at = 0.0
        pts += doubleArrayOf(p.x(line[0].lon), p.y(line[0].lat), 0.0)
        for ((a, b) in line.zipWithNext()) {
            val x0 = p.x(a.lon); val y0 = p.y(a.lat); val x1 = p.x(b.lon); val y1 = p.y(b.lat)
            val l = hypot(x1 - x0, y1 - y0); val n = maxOf(1, (l / 50.0).toInt())
            for (k in 1..n) { val f = k.toDouble() / n; pts += doubleArrayOf(x0 + (x1 - x0) * f, y0 + (y1 - y0) * f, at + l * f) }
            at += l
        }
        val bx = d.blocks.map { doubleArrayOf(p.x(it.lon), p.y(it.lat)) }
        val hit = pts.count { q -> bx.any { hypot(it[0] - q[0], it[1] - q[1]) <= COVER_M } }
        val by = HashMap<Int, Int>()   // reports per 400 m of route
        var sum = 0
        for ((i, b) in d.blocks.withIndex()) {
            if (b.dark <= 0) continue
            val q = pts.minByOrNull { hypot(bx[i][0] - it[0], bx[i][1] - it[1]) }!!
            if (hypot(bx[i][0] - q[0], bx[i][1] - q[1]) > NEAR_M) continue
            sum += b.dark
            by.merge((q[2] / 400.0).toInt(), b.dark, Int::plus)
        }
        val worst = by.maxByOrNull { it.value }?.takeIf { sum >= 3 && it.value * 2 >= sum }?.let { it.key * 400.0 + 200.0 }
        return Near(sum, hit.toDouble() / pts.size, worst, d.from, d.to, d.homes, door)
    }

    private fun day(d: LocalDate) = d.format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH))

    /** The line for the card, and whether it is a warning. */
    fun line(n: Near?): Pair<String, Boolean> {
        if (n == null || n.covered < 0.2) return "No incident data here, so nothing to go on" to false
        val part = if (n.covered < 0.9) " Part of the route has no data." else ""
        val when_ = "${day(n.from)} to ${day(n.to)}, 18:00–06:00"
        if (n.count == 0) return "No robberies or serious assaults reported within a block after dark ($when_). That doesn't make it safe.$part" to false
        val most = n.worstM?.let { " Most are around ${RGeo.miKm(it)} ${if (n.door) "from your start" else "along the path"}." } ?: ""
        val homes = if (n.homes) " Includes ones inside homes: this city doesn't say which." else ""
        return "${n.count} ${if (n.count == 1) "robbery or serious assault" else "robberies or serious assaults"} reported within a block after dark ($when_).$most$homes$part" to true
    }

    /** The short one for a route in the list: only when there is something to say. */
    fun small(n: Near?): String? = n?.takeIf { it.count > 0 }?.let { "${it.count} after-dark report${if (it.count == 1) "" else "s"} nearby" }

    // ---------------------------------------------------------------- reading (not on the main thread)

    /** The reports round [line]: null when no city data covers it. Throws when it couldn't be read. */
    fun read(ctx: Context, line: List<LL>, today: LocalDate = LocalDate.now()): Data? = city(line)?.let { c -> join(tiles(line).map { t ->
        val key = "incidents|1|${c.name}|${t.first}|${t.second}"
        val kept = RouteStore.cacheGet(ctx, key, KEEP_MS)?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (kept != null) parse(kept.getString("rows"), LocalDate.parse(kept.getString("since")), c.homes)
        else {
            val since = today.minusDays(DAYS)
            val body = RouteApis.incidents(url(t, since, c))
            val d = parse(body, since, c.homes)
            RouteStore.cachePut(ctx, key, JSONObject().put("since", since.toString()).put("rows", body).toString())
            d
        }
    }) }

    /** The whole run: the way from where you stay to the path (run or walked; not a drive) and the path, and whether it starts at your stay. */
    fun whole(pk: RouteFinder.Pick): Pair<List<LL>, Boolean> {
        val there = pk.access.path.takeIf { pk.access.mode != RouteFinder.Mode.DRIVE && it.size >= 2 }
        return if (there == null) pk.trail to false else (there + pk.trail) to true
    }

    /** Everything known about a pick: [failed] when the reading failed. */
    class Found(val near: Map<String, Near>, val failed: Boolean = false)

    fun forPicks(ctx: Context, picks: List<RouteFinder.Pick>): Found {
        val m = HashMap<String, Near>()
        var bad = false
        for (pk in picks) runCatching { whole(pk).let { (l, door) -> read(ctx, l)?.let { near(it, l, door) } }?.let { m[pk.id] = it } }
            .onFailure { bad = true; DebugLog.log(null, "NET", "routes: incident data not read: ${it.javaClass.simpleName}") }
        return Found(m, bad)
    }
}
