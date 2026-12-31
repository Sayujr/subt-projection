package dev.subt.trainingwidget

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Shade on a route, on the phone: the sun's position (NOAA, [SolarPos]) and a ray from each route sample toward the sun's azimuth.
 * The point is shaded when the ray meets a building taller than distance × tan(elevation) (height tag, else levels × 3.2 m, else 9 m
 * estimated) or a tree crown (natural=tree: radius 4 m, 10 m tall; tree_row: a 4 m band, 10 m; a wood: 15 m, and under it).
 * Heights are above the ground; the runner's eye is taken as 1.5 m.
 */
class ShadeModel(val proj: RGeo.Proj) {
    class Building(val xs: DoubleArray, val ys: DoubleArray, val h: Double, val known: Boolean)
    class Wood(val xs: DoubleArray, val ys: DoubleArray)

    val buildings = ArrayList<Building>()
    val woods = ArrayList<Wood>()
    val trees = ArrayList<Pair<Double, Double>>()
    /** Tree-row segments: x0, y0, x1, y1. */
    val rows = ArrayList<DoubleArray>()

    private val bIdx = GridIndex(50.0)
    private val wIdx = GridIndex(50.0)
    private val tIdx = GridIndex(25.0)
    private val rIdx = GridIndex(25.0)
    private var maxH = 15.0

    fun addBuilding(xs: DoubleArray, ys: DoubleArray, height: Double?) {
        if (xs.size < 3) return
        val b = Building(xs, ys, height ?: EST_BUILDING, height != null)
        bIdx.add(buildings.size, xs.min(), ys.min(), xs.max(), ys.max())
        buildings += b
        maxH = max(maxH, b.h)
    }

    fun addWood(xs: DoubleArray, ys: DoubleArray) {
        if (xs.size < 3) return
        wIdx.add(woods.size, xs.min(), ys.min(), xs.max(), ys.max())
        woods += Wood(xs, ys)
    }

    fun addTree(x: Double, y: Double) {
        tIdx.add(trees.size, x - TREE_R, y - TREE_R, x + TREE_R, y + TREE_R)
        trees += x to y
    }

    fun addTreeRow(xs: DoubleArray, ys: DoubleArray) {
        for (i in 0 until xs.size - 1) {
            rIdx.add(rows.size, min(xs[i], xs[i + 1]) - ROW_R, min(ys[i], ys[i + 1]) - ROW_R, max(xs[i], xs[i + 1]) + ROW_R, max(ys[i], ys[i + 1]) + ROW_R)
            rows += doubleArrayOf(xs[i], ys[i], xs[i + 1], ys[i + 1])
        }
    }

    private val tmp = ArrayList<Int>()

    /** Under a building or tree crown, or the sun is behind one (or below the horizon). */
    fun shaded(x: Double, y: Double, azDeg: Double, elevDeg: Double): Boolean {
        if (elevDeg <= 0.5) return true
        val te = tan(RGeo.rad(elevDeg))
        val dx = sin(RGeo.rad(azDeg)); val dy = cos(RGeo.rad(azDeg))
        // woods: under the canopy, or a wood edge in the sun's way
        val wReach = min(MAX_RAY, (WOOD_H - EYE) / te)
        tmp.clear(); wIdx.query(min(x, x + dx * wReach), min(y, y + dy * wReach), max(x, x + dx * wReach), max(y, y + dy * wReach), tmp)
        for (i in tmp) {
            val w = woods[i]
            if (Plane.inside(x, y, w.xs, w.ys)) return true
            val t = rayPoly(x, y, dx, dy, w.xs, w.ys) ?: continue
            if (t <= wReach && WOOD_H - EYE > t * te) return true
        }
        // single trees
        val tReach = min(MAX_RAY, (TREE_H - EYE) / te + TREE_R)
        tmp.clear(); tIdx.query(min(x, x + dx * tReach) - TREE_R, min(y, y + dy * tReach) - TREE_R, max(x, x + dx * tReach) + TREE_R, max(y, y + dy * tReach) + TREE_R, tmp)
        for (i in tmp) {
            val (cx, cy) = trees[i]
            val px = cx - x; val py = cy - y
            val along = px * dx + py * dy
            if (along < -TREE_R) continue
            val perp = kotlin.math.abs(px * dy - py * dx)
            if (perp > TREE_R) continue
            val t = max(0.0, along - sqrt(TREE_R * TREE_R - perp * perp))
            if (TREE_H - EYE > t * te) return true
        }
        // tree rows: march along the ray
        if (rows.isNotEmpty()) {
            var t = 0.0
            while (t <= tReach) {
                if (TREE_H - EYE <= t * te) break
                val qx = x + dx * t; val qy = y + dy * t
                tmp.clear(); rIdx.query(qx - ROW_R, qy - ROW_R, qx + ROW_R, qy + ROW_R, tmp)
                for (i in tmp) { val s = rows[i]; if (Plane.segDist(qx, qy, s[0], s[1], s[2], s[3]) <= ROW_R) return true }
                t += 2.0
            }
        }
        // buildings
        val bReach = min(MAX_RAY, (maxH - EYE) / te)
        tmp.clear(); bIdx.query(min(x, x + dx * bReach), min(y, y + dy * bReach), max(x, x + dx * bReach), max(y, y + dy * bReach), tmp)
        for (i in tmp) {
            val b = buildings[i]
            if (Plane.inside(x, y, b.xs, b.ys)) return true
            val t = rayPoly(x, y, dx, dy, b.xs, b.ys) ?: continue
            if (b.h - EYE > t * te) return true
        }
        return false
    }

    private fun rayPoly(x: Double, y: Double, dx: Double, dy: Double, xs: DoubleArray, ys: DoubleArray): Double? {
        var best: Double? = null
        for (i in xs.indices) {
            val j = (i + 1) % xs.size
            val t = Plane.raySeg(x, y, dx, dy, xs[i], ys[i], xs[j], ys[j]) ?: continue
            if (best == null || t < best) best = t
        }
        return best
    }

    /** Buildings within [r] m of (x, y): how many, and how many with a mapped height or levels. Trees / woods within [r]: any. */
    fun near(x: Double, y: Double, r: Double): Triple<Int, Int, Boolean> {
        tmp.clear(); bIdx.query(x - r, y - r, x + r, y + r, tmp)
        var n = 0; var k = 0
        for (i in tmp) {
            val b = buildings[i]
            val d = (b.xs.indices).minOf { j -> val jj = (j + 1) % b.xs.size; Plane.segDist(x, y, b.xs[j], b.ys[j], b.xs[jj], b.ys[jj]) }
            if (d <= r) { n++; if (b.known) k++ }
        }
        tmp.clear(); tIdx.query(x - r, y - r, x + r, y + r, tmp)
        var trees = tmp.any { hypot(this.trees[it].first - x, this.trees[it].second - y) <= r }
        if (!trees) { tmp.clear(); rIdx.query(x - r, y - r, x + r, y + r, tmp); trees = tmp.isNotEmpty() }
        if (!trees) { tmp.clear(); wIdx.query(x - r, y - r, x + r, y + r, tmp); trees = tmp.isNotEmpty() }
        return Triple(n, k, trees)
    }

    companion object {
        const val EST_BUILDING = 9.0
        const val TREE_R = 4.0
        const val TREE_H = 10.0
        const val ROW_R = 4.0
        const val WOOD_H = 15.0
        const val EYE = 1.5
        const val MAX_RAY = 300.0
    }
}

/** Shade along a run: the route visited at times from the start, for every start hour 06–18 and the planned start. */
object RouteShade {
    enum class Confidence(val word: String) { HIGH("high"), MEDIUM("medium"), LOW("low") }

    /** A point of the run (local metres) and when you pass it (seconds after the start). */
    class Visit(val x: Double, val y: Double, val atSec: Double)

    class Result(
        /** Start hour (06–18) → shaded fraction 0..1. */
        val byHour: Map<Int, Double>,
        /** Start hour → fraction of the run in the dark. */
        val darkByHour: Map<Int, Double>,
        val confidence: Confidence,
        val buildingsNear: Int,
        val buildingsKnown: Int,
        val treesMapped: Boolean,
        /** Shaded fraction from trees / woods alone at the reference hour (for the "Trees" line), and from buildings alone. */
        val treeFrac: Double,
        val buildingFrac: Double,
    ) {
        /** Shade while the sun is up, by start hour: the dark part of a run is left out, and a run mostly in the dark has none (before sunrise is not shade). */
        val sunHours: Map<Int, Double> get() = lightOnly(byHour, darkByHour)
    }

    fun lightOnly(shade: Map<Int, Double>, dark: Map<Int, Double>): Map<Int, Double> = shade.filterKeys { (dark[it] ?: 0.0) < 0.5 }
        .mapValues { (h, s) -> val k = dark[h] ?: 0.0; ((s - k) / (1 - k)).coerceIn(0.0, 1.0) }

    /**
     * Visits of an out-and-back: [access] (run there and back, when it is run) and the [trail] out and back, every [step] m, at [speed] m/s.
     * Points are local metres; [access] may be empty. A loop ([loop]) is run round instead of out and back; [reps] times or laps.
     */
    fun visits(access: List<Pair<Double, Double>>, trail: List<Pair<Double, Double>>, speed: Double, step: Double = 20.0, loop: Boolean = false, reps: Int = 1): List<Visit> {
        val a = resample(access, step)
        val t = resample(trail, step)
        val aLen = a.lastOrNull()?.third ?: 0.0
        val tLen = t.lastOrNull()?.third ?: 0.0
        val out = ArrayList<Visit>()
        for ((x, y, d) in a) out += Visit(x, y, d / speed)
        val once = if (loop) tLen else 2 * tLen
        for (k in 0 until reps) for ((x, y, d) in t) {
            out += Visit(x, y, (aLen + k * once + d) / speed)
            if (!loop) out += Visit(x, y, (aLen + k * once + 2 * tLen - d) / speed)
        }
        val back = aLen + reps * once
        for ((x, y, d) in a) out += Visit(x, y, (back + aLen - d) / speed)
        return out
    }

    /** Points every [step] m along a polyline: (x, y, distance from the start). */
    fun resample(pts: List<Pair<Double, Double>>, step: Double): List<Triple<Double, Double, Double>> {
        if (pts.isEmpty()) return emptyList()
        val out = ArrayList<Triple<Double, Double, Double>>()
        out += Triple(pts[0].first, pts[0].second, 0.0)
        var acc = 0.0; var next = step
        for (i in 1 until pts.size) {
            val (x0, y0) = pts[i - 1]; val (x1, y1) = pts[i]
            val l = hypot(x1 - x0, y1 - y0)
            if (l <= 0) continue
            while (next <= acc + l) {
                val f = (next - acc) / l
                out += Triple(x0 + (x1 - x0) * f, y0 + (y1 - y0) * f, next)
                next += step
            }
            acc += l
        }
        if (acc - out.last().third > step / 2) out += Triple(pts.last().first, pts.last().second, acc)
        return out
    }

    /** Shaded fraction of [visits] for a run starting at [startMs], the sun taken at the route's centre ([lat]/[lon]). */
    fun fraction(m: ShadeModel, visits: List<Visit>, startMs: Long, lat: Double, lon: Double): Pair<Double, Double> {
        if (visits.isEmpty()) return 0.0 to 0.0
        val cache = HashMap<Long, SolarPos.Pos>()
        var sh = 0; var dark = 0
        for (v in visits) {
            val t = startMs + (v.atSec * 1000).toLong()
            val bucket = t / 120_000L
            val p = cache.getOrPut(bucket) { SolarPos.at(bucket * 120_000L + 60_000L, lat, lon) }
            if (p.elevation <= 0.5) { dark++; sh++; continue }
            if (m.shaded(v.x, v.y, p.azimuth, p.elevation)) sh++
        }
        return sh.toDouble() / visits.size to dark.toDouble() / visits.size
    }

    /**
     * Shade for every start hour 06–18 on the day starting at [dayStartMs] (local midnight), and the confidence: high when most nearby
     * buildings have a height or levels and trees are mapped; medium when many heights are estimated; low with no buildings or trees
     * mapped near the route.
     */
    fun compute(m: ShadeModel, visits: List<Visit>, dayStartMs: Long, lat: Double, lon: Double, refHour: Int = 8): Result {
        val by = LinkedHashMap<Int, Double>(); val dk = LinkedHashMap<Int, Double>()
        for (h in 6..18) { val (s, d) = fraction(m, visits, dayStartMs + h * 3600_000L, lat, lon); by[h] = s; dk[h] = d }
        var n = 0; var k = 0; var trees = false
        val seen = HashSet<Long>()
        for (v in visits) {
            val key = (Math.round(v.x / 40) shl 32) xor (Math.round(v.y / 40) and 0xffffffffL)
            if (!seen.add(key)) continue
            val (a, b, t) = m.near(v.x, v.y, 30.0)
            n += a; k += b; trees = trees || t
        }
        val conf = confidence(n, k, trees)
        // split by cause at the reference hour: trees only / buildings only
        val treeOnly = ShadeModel(m.proj).also { t -> m.woods.forEach { t.addWood(it.xs, it.ys) }; m.trees.forEach { t.addTree(it.first, it.second) }; m.rows.forEach { r -> t.addTreeRow(doubleArrayOf(r[0], r[2]), doubleArrayOf(r[1], r[3])) } }
        val bOnly = ShadeModel(m.proj).also { b -> m.buildings.forEach { b.addBuilding(it.xs, it.ys, if (it.known) it.h else null) } }
        val refMs = dayStartMs + refHour * 3600_000L
        return Result(by, dk, conf, n, k, trees, fraction(treeOnly, visits, refMs, lat, lon).first, fraction(bOnly, visits, refMs, lat, lon).first)
    }

    fun confidence(buildings: Int, known: Int, trees: Boolean): Confidence = when {
        buildings == 0 && !trees -> Confidence.LOW
        buildings == 0 -> Confidence.HIGH
        known >= buildings * 0.6 && trees -> Confidence.HIGH
        else -> Confidence.MEDIUM
    }
}
