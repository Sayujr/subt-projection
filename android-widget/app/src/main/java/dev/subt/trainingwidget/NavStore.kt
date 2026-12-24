package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A route ready to navigate: the GPX, its line, turns, turnaround, end and warnings. */
class NavPlan(
    val title: String,
    val file: File,
    val route: NavGpx.Route,
    val line: NavLine,
    val turns: List<NavTurn>,
    val turnaroundGpx: Double?,
    val endAlong: Double,
    val stretches: List<NavStretch>,
    val unpaved: List<Boolean?>,
    val annot: NavOsm.Annot?,
) {
    val outAndBack: Boolean = line.isOutAndBack()
    val start: LL get() = LL(line.pts.first().lat, line.pts.first().lon)
    val end: LL get() = line.llAt(endAlong)
    /** The turnaround to use when the user picks none: the GPX's, else an out-and-back's farthest point. */
    val naturalTurnaround: Double? get() = turnaroundGpx ?: if (outAndBack) line.farthestAlong() else null
    val climbM: Double get() = line.up[line.n - 1]
}

/**
 * Navigation files on this phone: loading a GPX into a [NavPlan], the offline copy (the GPX plus the names, surfaces and sidewalk tags
 * the app's map data gave it, so navigation works with no signal), and the course file for the watch.
 */
object NavStore {
    private const val PREFS = "nav_run"

    fun dir(ctx: Context) = File(ctx.filesDir, "nav").apply { mkdirs() }

    fun safe(title: String): String = title.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).ifBlank { "route" }

    fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Reads and works out a route. Blocking (file IO and the map-data pass); run it off the main thread. Null when it has no track. */
    fun load(ctx: Context, path: String, titleIn: String?): NavPlan? {
        val f = File(path)
        if (!f.isFile) return null
        val route = NavGpx.parse(f.readText())
        if (route.pts.size < 2) return null
        val title = titleIn?.takeIf { it.isNotBlank() } ?: route.name ?: f.nameWithoutExtension
        val line = NavLine(route.pts)
        val annot = sidecar(ctx, title, line.n) ?: runCatching {
            RouteEngine.last?.data?.ways?.let { NavOsm.annotate(line, it) }?.takeIf { it.any }
        }.getOrNull()
        // names: the GPX's own first, then the map data's
        val names = route.pts.mapIndexed { i, p -> p.name ?: annot?.names?.getOrNull(i) }
        val turns = NavTurns.detect(line, names, annot?.junction ?: emptyList())
        val gpxStretches = NavMarks.stretches(line, route.wpts)
        val stretches = if (gpxStretches.isNotEmpty()) gpxStretches else annot?.let { NavOsm.stretches(line, it) } ?: emptyList()
        return NavPlan(title, f, route, line, turns, NavMarks.turnaroundAlong(line, route.wpts), NavMarks.endAlong(line, route.wpts),
            stretches, annot?.unpaved ?: emptyList(), annot)
    }

    private fun arr(l: List<Any?>): JSONArray = JSONArray().apply { l.forEach { put(it ?: JSONObject.NULL) } }

    /** Keeps the route and what the map data said about it on this phone. Returns the kept GPX. */
    fun saveOffline(ctx: Context, plan: NavPlan): File {
        val name = safe(plan.title)
        val gpx = File(dir(ctx), "$name.gpx")
        if (plan.file.canonicalPath != gpx.canonicalPath) plan.file.copyTo(gpx, overwrite = true)
        val o = JSONObject().put("title", plan.title).put("points", plan.line.n).put("saved", System.currentTimeMillis())
        plan.annot?.let { a ->
            o.put("names", arr(a.names)).put("unpaved", arr(a.unpaved)).put("junction", arr(a.junction)).put("noWalk", arr(a.noWalk))
        }
        File(dir(ctx), "$name.json").writeText(o.toString())
        return gpx
    }

    private fun sidecar(ctx: Context, title: String, points: Int): NavOsm.Annot? = runCatching {
        val f = File(dir(ctx), safe(title) + ".json")
        if (!f.isFile) return null
        val o = JSONObject(f.readText())
        if (o.optInt("points") != points || !o.has("names")) return null
        fun strs(k: String): List<String?> { val a = o.getJSONArray(k); return (0 until a.length()).map { if (a.isNull(it)) null else a.getString(it) } }
        fun bools(k: String): List<Boolean?> { val a = o.getJSONArray(k); return (0 until a.length()).map { if (a.isNull(it)) null else a.getBoolean(it) } }
        NavOsm.Annot(strs("names"), bools("unpaved"), bools("junction"), strs("noWalk"))
    }.getOrNull()

    /** Routes kept on this phone: (title, GPX file), newest first. */
    fun offline(ctx: Context): List<Pair<String, File>> =
        (dir(ctx).listFiles { f -> f.name.endsWith(".gpx") } ?: emptyArray()).sortedByDescending { it.lastModified() }.map { g ->
            val t = runCatching { JSONObject(File(g.parentFile, g.nameWithoutExtension + ".json").readText()).optString("title") }.getOrNull()
            (t?.takeIf { it.isNotBlank() } ?: g.nameWithoutExtension) to g
        }

    fun hasOffline(ctx: Context, title: String) = File(dir(ctx), safe(title) + ".gpx").isFile

    /** The route as a GPX course (track with heights, turnaround and end as course points), in the share folder; returns its file name. */
    fun courseFile(ctx: Context, plan: NavPlan, turnaround: Double?): String {
        val marks = ArrayList<NavGpx.Wpt>()
        turnaround?.let { val p = plan.line.llAt(it); marks += NavGpx.Wpt(p.lat, p.lon, "Turnaround", "turnaround", null) }
        if (plan.endAlong < plan.line.total - 20) { val p = plan.end; marks += NavGpx.Wpt(p.lat, p.lon, "End", "end", null) }
        val fn = "course-" + safe(plan.title) + ".gpx"
        val d = File(ctx.cacheDir, "shared").apply { mkdirs() }
        File(d, fn).writeText(NavGpx.course(plan.title, plan.line.pts, marks))
        return fn
    }
}
