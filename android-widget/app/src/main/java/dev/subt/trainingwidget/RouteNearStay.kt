package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * "Routes near your stay" on the Where to run page: chips Trail / Hilly / Shady / Flat / Loop / Night-safe and a few routes in each,
 * from the finder's picks (each already sized to today's planned run), measured along the way: off-road share, climb (terrain tiles),
 * shade at your start, the street part and its sidewalks / shoulders. Each card: Map ›, ▶ Flyover, → Send to watch.
 */
object RouteNearStay {
    /** What the section remembers between redraws of the page. */
    class State {
        var cat: RouteCats.Cat? = null
        var summit = false
        var forOut: RouteEngine.Output? = null
        var infos: Map<String, RouteCats.Info> = emptyMap()
        var busy = false
        var heightsKnown = false
    }

    /** The course of a pick as you'd run it: the run-in when it is run, the trail out and back (or round the loop), and home. */
    fun course(pk: RouteFinder.Pick): List<LL> {
        val runIn = if (pk.access.mode == RouteFinder.Mode.RUN || pk.access.mode == RouteFinder.Mode.DOOR) pk.access.path else emptyList()
        return if (pk.kind == RouteFinder.Kind.LOOP) runIn + pk.trail + runIn.reversed() else runIn + pk.trail + pk.trail.reversed() + runIn.reversed()
    }

    /** The way out of a pick (or once round the loop), with the run-in when it is run. */
    fun way(pk: RouteFinder.Pick): List<LL> =
        (if (pk.access.mode == RouteFinder.Mode.RUN || pk.access.mode == RouteFinder.Mode.DOOR) pk.access.path else emptyList()) + pk.trail

    /** Is the route's highest point a top: nothing more than 8 m higher within 250 m of it (terrain). */
    fun isSummit(g: ElevGrid, pts: List<RPoint>): Boolean {
        val top = pts.filter { it.ele != null }.maxByOrNull { it.ele!! } ?: return false
        val te = top.ele!!
        // the top must be clearly above the start (a real climb), and the highest thing around
        if (te - (pts.first().ele ?: te) < 25) return false
        val proj = RGeo.Proj(top.lat, top.lon)
        for (r in listOf(80.0, 160.0, 250.0)) for (k in 0 until 12) {
            val a = Math.PI * 2 * k / 12
            val e = g.at(proj.lat(r * Math.sin(a)), proj.lon(r * Math.cos(a))) ?: continue
            if (e > te + 8) return false
        }
        return true
    }

    /** Measures every pick (blocking): surfaces and road safety from the map data, climb and summits from terrain tiles at zoom 13. */
    fun analyse(ctx: Context, o: RouteEngine.Output, allowNet: Boolean): Pair<Map<String, RouteCats.Info>, Boolean> {
        val picks = (o.picks + o.otherPicks).distinctBy { it.id }
        if (picks.isEmpty()) return emptyMap<String, RouteCats.Info>() to false
        val courses = picks.associate { it.id to course(it) }
        val all = courses.values.flatten()
        val box = RGeo.BBox.of(all.map { it.lat to it.lon })?.pad(300.0)
        val g = box?.let { runCatching { TerrainTiles.grid(ctx, it, 13, allowNet, maxTiles = 36) }.getOrNull() }
        val planned = o.speed?.let { o.input.runMin * 60.0 * it }
        // not good enough after dark: closed, unlit, a park or back streets
        val nightClosed = picks.filter { RouteFinder.nightWhy(it.metrics(), false) != null }.map { it.id }.toSet()
        val out = HashMap<String, RouteCats.Info>()
        for (pk in picks) runCatching {
            val c = courses[pk.id] ?: return@runCatching
            val pts = RouteMatch.points(c)
            RouteMatch.match(pts, o.data)
            if (g != null) {
                val sm = RouteProfile.smooth(pts.map { g.at(it.lat, it.lon) }, 2)
                pts.forEachIndexed { k, p -> p.ele = sm[k] }
            }
            val t = RouteProfile.totals(pts)
            val climb = if (g != null && pts.any { it.ele != null }) RouteProfile.climbDrop(pts.map { it.ele }).first else null
            out[pk.id] = RouteCats.Info(
                totalM = t.totalM, offroad = t.offroadFrac, climbM = climb, shade = pk.shadeAt, loop = pk.kind == RouteFinder.Kind.LOOP,
                lit = pk.litFrac, closedAtNight = pk.id in nightClosed || (o.night && pk.closed), street = t.street,
                fit = planned?.takeIf { it > 0 }?.let { pk.totalM / it },
                accessMin = if (pk.access.mode == RouteFinder.Mode.WALK || pk.access.mode == RouteFinder.Mode.DRIVE) pk.access.minutes else 0,
                summit = g != null && isSummit(g, pts), totals = t,
            )
        }.onFailure { DebugLog.error("routes: categories ${pk.name}", it) }
        return out to (g != null)
    }

    private fun travelling(ctx: Context): Boolean = runCatching { TravelStore.activeStop(ctx) != null }.getOrDefault(false)

    /** The section; [redraw] redraws the page (after the measuring finishes, or a chip is tapped). */
    fun section(a: Activity, ui: GymUi, col: LinearLayout, o: RouteEngine.Output, st: State, redraw: () -> Unit) {
        val travel = travelling(a)
        if (st.forOut !== o && !st.busy) {
            st.busy = true
            val target = o
            Thread {
                val r = runCatching { analyse(a.applicationContext, target, allowNet = true) }.onFailure { DebugLog.error("routes: categories", it) }.getOrNull()
                a.runOnUiThread {
                    st.busy = false
                    st.forOut = target
                    st.infos = r?.first.orEmpty(); st.heightsKnown = r?.second ?: false
                    if (!a.isFinishing) redraw()
                }
            }.start()
        }
        ui.text(col, "Routes near your stay", Ui.TITLE, GymColors.TEXT, bold = true, top = 6).apply { setPadding(ui.dp(4), ui.dp(6), 0, 0) }
        val distWord = o.speed?.let { " · " + RouteProfile.miKm(o.input.runMin * 60.0 * it) } ?: ""
        val whose = if (o.input.date == java.time.LocalDate.now()) "today's" else Gym.dayLabel(o.input.date) + "'s"
        val runWord = if (o.input.runPlanned) "$whose ${PlanCalc.dur(o.input.runMin)} ${o.input.runName.take(24)}" else "${PlanCalc.dur(o.input.runMin)} (no run planned)"
        ui.text(col, "${o.input.place} · $runWord$distWord", Ui.BODY_S, GymColors.DIM).apply { setPadding(ui.dp(4), 0, 0, ui.dp(4)) }

        val ready = st.forOut === o
        // in the dark only what is good enough then; by day the main-street route is for the Night-safe chip only
        val shown = if (o.night || o.dark) o.picks else (o.picks + o.otherPicks).distinctBy { it.id }.filter { !it.mainDoor || st.cat == RouteCats.Cat.NIGHT }
        val items = if (ready) shown.mapNotNull { pk -> st.infos[pk.id]?.let { pk to it } } else emptyList()
        val cat = st.cat ?: RouteCats.defaultCat(items, travel)
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        for (c in RouteCats.Cat.entries) row.addView(ui.chip(c.label, c == cat) { st.cat = c; redraw() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ui.dp(6) })
        row.addView(ui.chip(if (st.summit) "▲ Summit ✓" else "▲ Include a summit", st.summit) { st.summit = !st.summit; redraw() })
        col.addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(row); setPadding(0, ui.dp(4), 0, ui.dp(8)) })

        if (!ready) {
            ui.text(ui.card(col), if (o.partial || st.busy) "Measuring surfaces, sidewalks and climbs…" else "Getting ready…", Ui.BODY_S, GymColors.DIM)
            return
        }
        val ranked = RouteCats.rank(cat, items, travel, st.summit)
        if (ranked.isEmpty()) ui.text(ui.card(col), RouteCats.emptyText(cat, st.heightsKnown), Ui.BODY_S, GymColors.DIM)
        for ((n, pr) in ranked.withIndex()) card(a, ui, col, o, pr.first, pr.second, n + 1)
        val from = if (o.input.exact) "from your exact stay" else "from the city centre (set your stay for better picks)"
        val prefs = if (travel) " · travelling: trails, climbing and shade first" else ""
        ui.text(col, "Sized to $whose planned run · $from$prefs · streets: sidewalk better than shoulder better than none", Ui.LABEL, GymColors.FAINT, top = 2)
            .apply { setPadding(ui.dp(4), 0, 0, ui.dp(10)) }
    }

    private fun card(a: Activity, ui: GymUi, col: LinearLayout, o: RouteEngine.Output, pk: RouteFinder.Pick, x: RouteCats.Info, n: Int) {
        val c = ui.card(col)
        ui.text(c, "$n. ${pk.name}", Ui.LEAD, GymColors.TEXT, bold = true)
        val kind = when (pk.kind) { RouteFinder.Kind.LOOP -> "Loop"; else -> "Out & back" }
        val acc = if (pk.access.mode == RouteFinder.Mode.WALK || pk.access.mode == RouteFinder.Mode.DRIVE) " · " + RouteEngine.accessText(pk.access).lowercase() + " to the start" else ""
        ui.text(c, "$kind · ${RouteProfile.miKm(if (o.speed != null) pk.totalM else x.totalM)} in all$acc", Ui.BODY_S, GymColors.DIM, top = 2)
        RouteSplitUi.small(ui, c, pk, o.speed != null, o.input)
        RouteSafetyUi.small(ui, c, pk, o)
        // photos along the way, once they're here (no row and no empty boxes without them)
        val ph = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        c.addView(ph)
        val way = way(pk)
        RoutePhotos.load(a, way, 4) { l ->
            if (a.isFinishing || a.isDestroyed) return@load
            RoutePhotoUi.strip(ui, ph, l, null) { i ->
                runCatching { a.startActivity(RoutePhotoActivity.intent(a, l.map { it.first }, i, map = RouteMapActivity.pickIntent(a, o, pk))) }.onFailure { DebugLog.error("route photos: open", it) }
            }
        }
        ui.addView(c, OffroadBar(a, x.offroad), h = ui.dp(10), top = 10)
        ui.text(c, RouteCats.line(x), Ui.BODY_S, GymColors.GOOD, top = 8)
        x.totals?.let { t -> ui.text(c, RouteProfile.streetText(t), Ui.BODY_S, if (t.streetM < 30) GymColors.GOOD else RouteProfile.streetTone(t), top = 2) }
        val f = FlowRow(a, ui.dp(14))
        f.addView(link(a, "Map ›") { RouteMapActivity.openPick(a, o, pk) })
        f.addView(link(a, "▶ Flyover") { RouteMapActivity.openPick(a, o, pk, flyover = true) })
        f.addView(link(a, "Go to start ›") { RouteOut.toStart(a, pk.join, pk.access.mode == RouteFinder.Mode.DRIVE) })
        f.addView(link(a, "→ Send to watch") { RouteMapActivity.sendToWatch(a, "${pk.name} ${PlanCalc.dur(o.input.runMin)}", course(pk)) })
        c.addView(f, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) })
        c.setOnClickListener { RouteMapActivity.openPick(a, o, pk) }
    }

    private fun link(a: Activity, t: String, onClick: () -> Unit) = TextView(a).apply {
        text = t; textSize = Ui.BODY_S; setTextColor(GymColors.LINK); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val d = a.resources.displayMetrics.density
        setPadding(0, (4 * d).roundToInt(), 0, (4 * d).roundToInt())
        setOnClickListener { onClick() }
    }
}

/** Off-road (orange) against street (blue), the bar on each route card. */
class OffroadBar(ctx: Context, private val frac: Double) : View(ctx) {
    private val orange = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.ORANGE }
    private val blue = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = RouteColors.LINK }
    init { contentDescription = "${(frac * 100).roundToInt()}% off-road" }
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val x = (w * frac.coerceIn(0.0, 1.0)).toFloat()
        c.drawRect(RectF(0f, 0f, x, h), orange)
        c.drawRect(RectF(x, 0f, max(x, w), h), blue)
    }
}
