package dev.subt.trainingwidget

import android.app.Activity
import android.view.ViewGroup
import android.widget.LinearLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The elevation profile under the mini-map on Today's "Routes near you" card: from your stay to the turn (a loop: the way there and once
 * round), coloured by grade. Heights come from the same tiles as the route's map page, kept on the phone.
 */
object RouteClimb {
    /** The way there and the path as one line, start first. A drive has no way there, so it starts at the path. */
    fun line(b: RouteStore.Brief): List<LL> {
        val t = b.trail.map { LL(it.first, it.second) }
        if (t.size < 2) return emptyList()
        var w = b.way.map { LL(it.first, it.second) }
        fun off(p: LL) = RGeo.dist(p.lat, p.lon, t[0].lat, t[0].lon)
        if (w.size >= 2 && off(w.first()) < off(w.last())) w = w.reversed()
        return w + t
    }

    fun model(b: RouteStore.Brief, heights: (List<LL>) -> List<Double?>): RouteMapModel? {
        val l = line(b).takeIf { it.size >= 2 } ?: return null
        val m = HikeGround.model(b.name, HikeGround.To(l, RouteProfile.length(l), false, null), heights)
        return m.takeIf { x -> x.pts.count { it.ele != null } >= x.pts.size * 0.8 }
    }

    /** "+230 ft up · steepest 8%", or "flat" words when there is next to nothing. */
    fun words(m: RouteMapModel): String {
        val (up, down) = RouteProfile.climbDrop(m.pts.map { it.ele })
        val steep = (m.grades.maxOfOrNull { abs(it) } ?: 0.0).let { (it * 100).roundToInt() }
        fun ft(x: Double) = RouteProfile.ft(x)
        return (if (up < 3 && down < 3) "Flat" else "↑ ${ft(up)}  ↓ ${ft(down)}") + "\nsteepest $steep%"
    }

    fun at(m: RouteMapModel, i: Int): String {
        val k = i.coerceIn(0, m.pts.lastIndex)
        return listOfNotNull(RouteProfile.gradeText(m.grades[k]), m.pts[k].ele?.let { RouteProfile.ft(it) + " high" }).joinToString(" · ") + "\n" + RouteProfile.mi(m.pts[k].d) + " from the start"
    }

    private val done = object : LinkedHashMap<RouteStore.Brief, RouteMapModel>(8, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<RouteStore.Brief, RouteMapModel>?) = size > 6
    }

    fun keep(b: RouteStore.Brief, m: RouteMapModel) { synchronized(done) { done[b] = m } }

    /** Adds the profile and its line to [parent]; nothing when heights can't be had. */
    fun add(a: Activity, ui: GymUi, parent: LinearLayout, b: RouteStore.Brief) {
        if (b.trail.size < 2) return
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        parent.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        fun draw(m: RouteMapModel) {
            box.removeAllViews()
            val v = RouteProfileView(a).apply { heightDp = 92; model = m; contentDescription = "Elevation of ${b.name}: ${words(m)}".replace("\n", ", ") }
            box.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            val say = ui.text(box, words(m), 12f, GymColors.DIM)
            v.onCursor = { say.text = at(m, it) }
            v.onStretch = { i, j -> say.text = RouteProfile.stretchText(RouteProfile.stretch(m.pts, i, j)) }
        }
        synchronized(done) { done[b] }?.let { draw(it); return }
        val app = a.applicationContext
        Thread {
            val m = runCatching { model(b) { l -> TerrainTiles.heights(app, l, 14, !Net.offline) } }.onFailure { DebugLog.error("Today route card: heights", it) }.getOrNull() ?: return@Thread
            keep(b, m)
            a.runOnUiThread { if (!a.isFinishing) draw(m) }
        }.start()
    }
}
