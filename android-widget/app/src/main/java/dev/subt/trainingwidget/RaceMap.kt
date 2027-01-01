package dev.subt.trainingwidget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** The course from the organiser's own map: RunSignup's RaceJoy map of the event, else a Google My Maps link on the race's page. Pure. */
object RaceMap {
    /** RunSignup's id for the day of [eventId], which its map needs. */
    fun dayId(body: String, eventId: Long): Long? = runCatching {
        val a = JSONObject(body).getJSONObject("race").getJSONArray("events")
        (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.optLong("event_id") == eventId }?.optLong("race_event_days_id")?.takeIf { it > 0 }
    }.getOrNull()

    private const val JOY = "https://triperta-web1.racejoy.com"
    fun joyUrl(raceId: Long, dayId: Long, eventId: Long) = "$JOY/TRI_M2M15/Map/PublicMap?race_id=$raceId&race_event_days_id=$dayId&event_id=$eventId&show_elevation=1"
    /** The course file named in RaceJoy's map page. Only ever a file on RaceJoy itself. */
    fun joyKml(page: String): String? = Regex("""["']([^"'<>\s]*[^"'<>\s/]\.kml)["']""", RegexOption.IGNORE_CASE).find(page)?.groupValues?.get(1)?.let { p ->
        when { p.startsWith("$JOY/") -> p; "://" in p || p.startsWith("//") -> null; else -> "$JOY/" + p.trimStart('~', '.', '/') }
    }

    /** The ids of the Google maps a race's page links to. */
    fun googleIds(page: String): List<String> = Regex("""maps/d/[^"'\s<>]*?mid=([\w-]{20,64})""").findAll(page.replace("&amp;", "&")).map { it.groupValues[1] }.distinct().take(4).toList()
    fun googleUrl(id: String) = "https://www.google.com/maps/d/kml?mid=$id&forcekml=1"

    /** Every drawn line of a KML file, in its order. */
    fun lines(kml: String): List<List<LL>> = Regex("""<LineString>(.*?)</LineString>""", RegexOption.DOT_MATCHES_ALL).findAll(kml).mapNotNull { m ->
        val c = Regex("""<coordinates>(.*?)</coordinates>""", RegexOption.DOT_MATCHES_ALL).find(m.groupValues[1])?.groupValues?.get(1) ?: return@mapNotNull null
        c.trim().split(Regex("\\s+")).mapNotNull { p ->
            val x = p.split(","); val lo = x.getOrNull(0)?.toDoubleOrNull(); val la = x.getOrNull(1)?.toDoubleOrNull()
            if (lo == null || la == null || la !in -90.0..90.0 || lo !in -180.0..180.0) null else LL(la, lo)
        }.takeIf { it.size >= 2 }
    }.toList()

    /** Lines drawn piece by piece, joined where one starts within 200 m of the last one's end. */
    private fun joined(l: List<List<LL>>): List<List<LL>> {
        val out = ArrayList<List<LL>>(); var cur: List<LL> = emptyList()
        for (x in l) {
            cur = if (cur.isEmpty()) x else if (RouteProfile.length(listOf(cur.last(), x.first())) <= 200) cur + x else if (RouteProfile.length(listOf(cur.last(), x.last())) <= 200) cur + x.reversed() else { out += cur; x }
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }

    /** How far the drawn line may be from the race's distance and still be its course. */
    const val OFF = 0.12
    /** The line that is this race's course: the one nearest its distance; null when none comes close. */
    fun pick(l: List<List<LL>>, raceM: Double): List<LL>? = (l + joined(l)).map { it to abs(RouteProfile.length(it) - raceM) / raceM }.filter { it.second <= OFF }.minByOrNull { it.second }?.first

    /** "about +520 ft (159 m)". */
    fun climbText(upM: Double) = "about " + RouteProfile.upFtM(upM)

    val CLIMBS = listOf(0, 200, 500)
    /** [under] feet, 0 for any. A race whose climb isn't known only shows with "Any". */
    fun under(upM: Double?, under: Int) = under == 0 || (upM != null && upM / RGeo.M_PER_FT < under)
}

/** Reads and keeps the organisers' courses, a few at a time. Blocking: call off the main thread. */
object RaceMapStore {
    /** [profile] null: the organiser has no map the app can read. */
    class Course(val profile: RaceCourse.Profile?, val at: Long) { val up get() = profile?.upM }
    private val mem = java.util.concurrent.ConcurrentHashMap<Long, Course>()
    private val busy: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private const val OK_MS = 60L * 24 * 3600_000; private const val NONE_MS = 7L * 24 * 3600_000

    fun cached(eventId: Long): Course? = mem[eventId]
    fun isBusy(eventId: Long) = eventId in busy
    private fun file(ctx: Context, eventId: Long) = File(File(ctx.cacheDir, "race_maps").apply { mkdirs() }, "$eventId.json")

    /** The track as kept in the cache: every point's place and height. */
    internal fun toJson(p: RaceCourse.Profile?): String = JSONObject().put("p", if (p == null) JSONObject.NULL else JSONArray().apply {
        p.pts.forEach { put(JSONArray().put(Math.round(it.lat * 1e6) / 1e6).put(Math.round(it.lon * 1e6) / 1e6).put(Math.round((it.ele ?: 0.0) * 10) / 10.0)) } }).put("up", p?.upM ?: JSONObject.NULL).toString()
    internal fun fromJson(t: String): RaceCourse.Profile? {
        val o = JSONObject(t); val a = o.optJSONArray("p") ?: return null
        val x = (0 until a.length()).map { a.getJSONArray(it) }
        val p = RaceCourse.profile(x.map { LL(it.getDouble(0), it.getDouble(1)) }, x.map { null }) { l -> if (l.size == x.size) x.map { it.getDouble(2) } else {
            // resampled again on reading: the height of the nearest kept point, walking along
            var k = 0; l.map { q -> while (k < x.size - 1 && d2(q, x[k + 1]) <= d2(q, x[k])) k++; x[k].getDouble(2) } } } ?: return null
        return if (o.isNull("up")) p else RaceCourse.Profile(p.pts, p.grades, p.climbs, o.getDouble("up"), p.heights)
    }
    private fun d2(q: LL, a: JSONArray) = (q.lat - a.getDouble(0)).let { it * it } + (q.lon - a.getDouble(1)).let { it * it * 0.6 }

    fun load(ctx: Context, raceId: Long, eventId: Long, metres: Double, page: String?, force: Boolean = false): Course? {
        mem[eventId]?.takeIf { !force }?.let { return it }
        if (!busy.add(eventId)) return null
        try {
            val f = file(ctx, eventId); val now = System.currentTimeMillis()
            if (!force && f.isFile) runCatching { fromJson(f.readText()) }.onSuccess { p -> if (now - f.lastModified() < (if (p != null) OK_MS else NONE_MS)) return Course(p, f.lastModified()).also { mem[eventId] = it } }
            val line = find(raceId, eventId, metres, page)
            val p = line?.let { l -> RaceCourse.profile(l, l.map { null }) { RaceCourseStore.mapHeights(ctx, it) } }
            // a line whose heights couldn't be read now is tried again next time
            if (line != null && (p == null || p.heights == RaceCourse.Heights.NONE)) return Course(p, now).also { mem[eventId] = it }
            f.writeText(toJson(p))
            return Course(p, now).also { mem[eventId] = it }
        } catch (e: Exception) { DebugLog.error("race map", e); return null } finally { busy.remove(eventId) }
    }

    /** RaceJoy first, then the Google maps on the race's page. A map that isn't there is "no map"; no connection throws. */
    private fun find(raceId: Long, eventId: Long, metres: Double, page: String?): List<LL>? {
        val day = RaceMap.dayId(RaceNet.get(RaceFind.oneUrl(raceId)), eventId)
        if (day != null) runCatching { RaceMap.joyKml(RaceNet.get(RaceMap.joyUrl(raceId, day, eventId)))?.let { RaceMap.pick(RaceMap.lines(RaceNet.get(it)), metres) } }.getOrNull()?.let { return it }
        val html = page?.takeIf { it.startsWith("https://runsignup.com/") }?.let { runCatching { RaceNet.get(it) }.getOrNull() } ?: return null
        return RaceMap.googleIds(html).firstNotNullOfOrNull { id -> runCatching { RaceMap.pick(RaceMap.lines(RaceNet.get(RaceMap.googleUrl(id))), metres) }.getOrNull() }
    }
}

/** The course on shaded ground: blue, amber from 2% uphill, red from 4%; a mark every few miles, the start green. */
class CourseMapView(ctx: Context, private val p: RaceCourse.Profile) : View(ctx) {
    private val d = resources.displayMetrics.density
    private var ground: Bitmap? = null; private var groundBox: RectF? = null
    private val box = RGeo.BBox.of(p.pts.map { it.lat to it.lon })!!.let { b -> val side = max(RouteProfile.length(listOf(LL(b.s, b.w), LL(b.n, b.w))), RouteProfile.length(listOf(LL(b.s, b.w), LL(b.s, b.e)))); b.pad(max(300.0, side * 0.12)) }
    private val z = Terrain.zoomToFit(box.s, box.w, box.n, box.e, 700).coerceIn(8, Terrain.MAX_Z)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10f * d; textAlign = Paint.Align.CENTER; color = 0xFF14171F.toInt(); isFakeBoldText = true }

    init { contentDescription = "Map of the course, " + RaceCourse.sizeText(p.totalM, p.upM); clipToOutline = true
        outlineProvider = object : android.view.ViewOutlineProvider() { override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, 10 * d) } }

    /** Draws the ground once its tiles are on the phone. Blocking part off the main thread. */
    fun loadGround(a: android.app.Activity) = Thread {
        runCatching {
            val g = TerrainTiles.grid(a.applicationContext, box, z, true) ?: return@runCatching
            val px = ReliefPaint.pixels(g, (box.s + box.n) / 2, colours = false, contours = false)
            for (k in px.indices) if (!g.e[k].isNaN() && g.e[k] <= 0f) px[k] = 0xFF12202F.toInt()
            val b = Bitmap.createBitmap(px, g.w, g.h, Bitmap.Config.ARGB_8888)
            a.runOnUiThread { ground = b; groundBox = RectF(g.x0.toFloat(), g.y0.toFloat(), (g.x0 + g.w).toFloat(), (g.y0 + g.h).toFloat()); invalidate() }
        }.onFailure { DebugLog.error("race map ground", it) }
    }.start()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); if (w <= 0 || h <= 0) return
        c.drawColor(0xFF1A1F29.toInt())
        val x0 = Terrain.px(box.w, z); val x1 = Terrain.px(box.e, z); val y0 = Terrain.py(box.n, z); val y1 = Terrain.py(box.s, z)
        val k = min(w / (x1 - x0), h / (y1 - y0)); val ox = (w - (x1 - x0) * k) / 2; val oy = (h - (y1 - y0) * k) / 2
        fun sx(lon: Double) = ((Terrain.px(lon, z) - x0) * k + ox).toFloat()
        fun sy(lat: Double) = ((Terrain.py(lat, z) - y0) * k + oy).toFloat()
        groundBox?.let { g -> ground?.let { b -> fill.isFilterBitmap = true
            c.drawBitmap(b, null, RectF(((g.left - x0) * k + ox).toFloat(), ((g.top - y0) * k + oy).toFloat(), ((g.right - x0) * k + ox).toFloat(), ((g.bottom - y0) * k + oy).toFloat()), fill) } }
        fun tone(i: Int) = when { p.grades[i] >= RaceCourse.RED_GRADE -> 2; p.grades[i] >= RaceCourse.AMBER_GRADE -> 1; else -> 0 }
        val col = intArrayOf(0xFF4DA3F5.toInt(), 0xFFFFB21A.toInt(), 0xFFFF5A52.toInt())
        var i = 0
        while (i < p.pts.size - 1) {
            val t = tone(i); val path = Path().apply { moveTo(sx(p.pts[i].lon), sy(p.pts[i].lat)) }
            var j = i
            while (j < p.pts.size - 1 && tone(j) == t) { j++; path.lineTo(sx(p.pts[j].lon), sy(p.pts[j].lat)) }
            line.color = col[t]; c.drawPath(path, line); i = j
        }
        val step = RaceCourse.tick(p.totalMi); var m = step
        while (m < p.totalMi - step * 0.2) {
            val q = p.pts[p.indexAt(m * RGeo.M_PER_MI)]; val x = sx(q.lon); val y = sy(q.lat)
            fill.color = 0xFFFFFFFF.toInt(); c.drawCircle(x, y, 8f * d, fill); c.drawText(RaceWeek.num(m), x, y + 3.6f * d, txt); m += step
        }
        fun dot(q: RPoint, color: Int) { fill.color = 0xFF10131A.toInt(); c.drawCircle(sx(q.lon), sy(q.lat), 7f * d, fill); fill.color = color; c.drawCircle(sx(q.lon), sy(q.lat), 5f * d, fill) }
        dot(p.pts.last(), 0xFFF2F4F8.toInt()); dot(p.pts.first(), 0xFF3DD68C.toInt())
    }
}
