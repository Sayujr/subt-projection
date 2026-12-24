package dev.subt.trainingwidget

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Navigation, what the app's OSM map data adds to a route (pure): the street or trail name of each stretch, paved or unpaved, whether a
 * point is a junction, and road stretches tagged with no sidewalk. Used only when the app already has the area's map data (Where to run
 * fetched it, or the offline copy kept it); nothing is fetched for navigation.
 */
object NavOsm {
    /** Per route point: the name of the way leaving it, unpaved (true) / paved (false) / unknown, junction or not, and "no sidewalk" tags. */
    class Annot(val names: List<String?>, val unpaved: List<Boolean?>, val junction: List<Boolean?>, val noWalk: List<String?>) {
        val any: Boolean get() = names.any { it != null } || unpaved.any { it != null }
    }

    private val UNPAVED = setOf("unpaved", "gravel", "fine_gravel", "dirt", "earth", "ground", "grass", "mud", "sand", "compacted", "woodchips", "pebblestone", "rock")
    private val PAVED = setOf("paved", "asphalt", "concrete", "concrete:plates", "paving_stones", "sett", "chipseal", "metal", "wood")

    fun unpaved(w: Osm.Way): Boolean? {
        val s = w.tags["surface"]?.lowercase()
        if (s != null && s in UNPAVED) return true
        if (s != null && s in PAVED) return false
        return when (w.hw) {
            "track", "path", "bridleway" -> true
            null -> null
            else -> false
        }
    }

    /** "no sidewalk" / "no sidewalk · shoulder only" for a road tagged sidewalk=no (or none), else null. */
    fun noWalk(w: Osm.Way): String? {
        if (!Osm.isRoad(w)) return null
        val sw = (w.tags["sidewalk"] ?: w.tags["sidewalk:both"])?.lowercase() ?: return null
        if (sw != "no" && sw != "none") return null
        val sh = (w.tags["shoulder"] ?: "").lowercase()
        return if (sh == "yes" || sh == "both" || sh == "left" || sh == "right") "No sidewalk · shoulder only" else "No sidewalk"
    }

    fun annotate(line: NavLine, ways: List<Osm.Way>, nearM: Double = 15.0, junctionM: Double = 8.0): Annot {
        val p = line.proj
        // only ways near the route
        var x0 = Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y1 = -Double.MAX_VALUE
        for (i in 0 until line.n) { x0 = min(x0, line.x[i]); y0 = min(y0, line.y[i]); x1 = max(x1, line.x[i]); y1 = max(y1, line.y[i]) }
        val pad = 40.0
        class W(val w: Osm.Way, val xs: DoubleArray, val ys: DoubleArray)
        val near = ArrayList<W>()
        for (w in ways) {
            if (w.lat.isEmpty() || w.hw == null) continue
            val xs = DoubleArray(w.lon.size) { p.x(w.lon[it]) }
            val ys = DoubleArray(w.lat.size) { p.y(w.lat[it]) }
            if (xs.maxOrNull()!! < x0 - pad || xs.minOrNull()!! > x1 + pad || ys.maxOrNull()!! < y0 - pad || ys.minOrNull()!! > y1 + pad) continue
            near += W(w, xs, ys)
        }
        val names = ArrayList<String?>(); val unp = ArrayList<Boolean?>(); val junc = ArrayList<Boolean?>(); val nw = ArrayList<String?>()
        for (i in 0 until line.n) {
            // the stretch leaving this point: its middle (the last point: the point itself)
            val mx = if (i < line.n - 1) (line.x[i] + line.x[i + 1]) / 2 else line.x[i]
            val my = if (i < line.n - 1) (line.y[i] + line.y[i + 1]) / 2 else line.y[i]
            var best: W? = null; var bd = nearM
            var touching = 0
            for (w in near) {
                var d = Double.MAX_VALUE
                for (k in 0 until w.xs.size - 1) d = min(d, Plane.segDist(mx, my, w.xs[k], w.ys[k], w.xs[k + 1], w.ys[k + 1]))
                if (w.xs.size == 1) d = sqrt((mx - w.xs[0]) * (mx - w.xs[0]) + (my - w.ys[0]) * (my - w.ys[0]))
                if (d < bd) { bd = d; best = w }
                // junction: ways with a node at this point
                var hit = false
                for (k in w.xs.indices) {
                    val dx = w.xs[k] - line.x[i]; val dy = w.ys[k] - line.y[i]
                    if (dx * dx + dy * dy <= junctionM * junctionM) { hit = true; break }
                }
                if (hit) touching++
            }
            names += best?.w?.name
            unp += best?.let { unpaved(it.w) }
            nw += best?.let { noWalk(it.w) }
            junc += when { touching >= 2 -> true; touching == 1 -> false; else -> null }
        }
        return Annot(names, unp, junc, nw)
    }

    /** Runs of "no sidewalk" road at least [minM] long, as stretches to warn about. */
    fun stretches(line: NavLine, a: Annot, minM: Double = 50.0): List<NavStretch> {
        val out = ArrayList<NavStretch>()
        var i = 0
        while (i < line.n - 1) {
            val lab = a.noWalk.getOrNull(i)
            if (lab == null) { i++; continue }
            var j = i
            while (j < line.n - 1 && a.noWalk.getOrNull(j) == lab) j++
            val s = line.cum[i]; val e = line.cum[j]
            if (e - s >= minM) out += NavStretch(s, e, lab)
            i = j
        }
        return out
    }
}
