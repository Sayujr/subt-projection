package dev.subt.trainingwidget

import android.content.Context
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max

/**
 * Areas to keep out of, from the trip note: "Avoid Area X: 1st St to 5th St, Oak Ave to Elm Ave (41.0010,-105.0020; 41.0010,-104.9900; …)".
 * The words are for you; the corners (latitude,longitude, three or more, in order round the area) are what routes go around, with about
 * a block ([BLOCK_M]) to spare on every side. Never logged.
 */
object SafeAreas {
    const val BLOCK_M = 120.0

    class Area(val name: String, val corners: List<LL>)

    /** [noCorners]: areas named in the note that can't be placed, so routes don't go around them (the app says so). */
    class Parsed(val areas: List<Area>, val noCorners: List<String>)

    private val LINE = Regex("^avoid\\s+([^:(]+?)\\s*(?::([^(]*))?(?:\\(([^)]*)\\))?\\s*$", RegexOption.IGNORE_CASE)

    fun parse(text: String?): Parsed {
        val ok = ArrayList<Area>(); val bad = ArrayList<String>()
        for (raw in text.orEmpty().lines()) {
            val m = LINE.find(raw.trim().trimStart('-', '•', '*').trim()) ?: continue
            val name = m.groupValues[1].trim().take(60)
            val parts = m.groupValues[3].split(';').map { it.trim() }.filter { it.isNotEmpty() }
            val pts = parts.mapNotNull { p ->
                val la = p.substringBefore(',').trim().toDoubleOrNull(); val lo = p.substringAfter(',', "").trim().toDoubleOrNull()
                if (la != null && lo != null && la in -90.0..90.0 && lo in -180.0..180.0) LL(la, lo) else null
            }
            if (pts.size >= 3 && pts.size == parts.size) ok += Area(name, pts) else bad += name
        }
        return Parsed(ok, bad)
    }

    fun of(ctx: Context): Parsed = parse(runCatching { TravelStore.trip(ctx)?.raw }.getOrNull())

    /** Changes when the note's areas do, so routes worked out before that aren't shown any more. */
    fun key(ctx: Context): Int = of(ctx).areas.joinToString("|") { a -> a.name + a.corners.joinToString(";") { "${it.lat},${it.lon}" } }.hashCode()

    /** The areas on a flat map: is a point in one, or within a block of it? */
    class Zones(val areas: List<Area>, proj: RGeo.Proj) {
        private val xs = areas.map { a -> DoubleArray(a.corners.size) { proj.x(a.corners[it].lon) } }
        private val ys = areas.map { a -> DoubleArray(a.corners.size) { proj.y(a.corners[it].lat) } }

        fun at(x: Double, y: Double): Area? {
            for (k in areas.indices) {
                val px = xs[k]; val py = ys[k]
                if (x < px.min() - BLOCK_M || x > px.max() + BLOCK_M || y < py.min() - BLOCK_M || y > py.max() + BLOCK_M) continue
                if (Plane.inside(x, y, px, py) || px.indices.any { i -> val j = (i + 1) % px.size; Plane.segDist(x, y, px[i], py[i], px[j], py[j]) <= BLOCK_M }) return areas[k]
            }
            return null
        }

        /** A straight piece of a way that touches an area anywhere (checked every 40 m). */
        fun crosses(x0: Double, y0: Double, x1: Double, y1: Double): Boolean {
            if (areas.isEmpty()) return false
            val n = max(1, ceil(hypot(x1 - x0, y1 - y0) / 40.0).toInt())
            return (0..n).any { val f = it.toDouble() / n; at(x0 + (x1 - x0) * f, y0 + (y1 - y0) * f) != null }
        }
    }

    fun crosses(areas: List<Area>, line: List<LL>): Boolean {
        if (areas.isEmpty() || line.isEmpty()) return false
        val p = RGeo.Proj(line[0].lat, line[0].lon); val z = Zones(areas, p)
        return line.zipWithNext().any { (a, b) -> z.crosses(p.x(a.lon), p.y(a.lat), p.x(b.lon), p.y(b.lat)) }
    }

    /** The areas a route passes nearby (within 800 m of its box): the ones worth saying it goes around. */
    fun near(areas: List<Area>, box: RGeo.BBox): List<Area> {
        val b = box.pad(800.0)
        return areas.filter { a -> val o = RGeo.BBox.of(a.corners.map { it.lat to it.lon })!!; o.s <= b.n && o.n >= b.s && o.w <= b.e && o.e >= b.w }
    }
}
