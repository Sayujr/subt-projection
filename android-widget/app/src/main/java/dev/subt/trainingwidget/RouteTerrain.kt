package dev.subt.trainingwidget

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Altitude relief, the pure maths (no Android): AWS Terrain Tiles ("terrarium" PNGs, elevation = R × 256 + G + B / 256 − 32768 m),
 * the web-map tile grid, hillshade from the slope, height colours and contour lines. The tiles are fetched and cached by
 * [TerrainTiles]; the map is drawn by [ReliefMapView].
 */
object Terrain {
    const val TILE = 256
    const val MAX_Z = 15
    const val URL = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/"

    fun url(z: Int, x: Int, y: Int): String = "$URL$z/$x/$y.png"

    /** Metres above sea level from a terrarium pixel's red, green and blue (0..255). */
    fun decode(r: Int, g: Int, b: Int): Double = r * 256.0 + g + b / 256.0 - 32768.0

    /** The same from an ARGB colour int (alpha ignored). */
    fun decodeArgb(c: Int): Double = decode((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF)

    /** A whole tile's pixels (ARGB, row by row) → metres. */
    fun decodeTile(px: IntArray): FloatArray = FloatArray(px.size) { decodeArgb(px[it]).toFloat() }

    // ---------------------------------------------------------------- the tile grid (web Mercator, 256 px tiles)

    /** Global pixel x of [lon] at zoom [z]. */
    fun px(lon: Double, z: Int): Double = (lon + 180.0) / 360.0 * TILE * (1 shl z)

    /** Global pixel y of [lat] at zoom [z] (0 at the top, north). */
    fun py(lat: Double, z: Int): Double {
        val r = lat.coerceIn(-85.0511, 85.0511) * PI / 180.0
        return (1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0 * TILE * (1 shl z)
    }

    fun lonOf(px: Double, z: Int): Double = px / (TILE * (1 shl z)) * 360.0 - 180.0

    fun latOf(py: Double, z: Int): Double {
        val n = PI - 2.0 * PI * py / (TILE * (1 shl z))
        return 180.0 / PI * atan(0.5 * (exp(n) - exp(-n)))
    }

    /** Ground metres per pixel at [lat] and zoom [z]. */
    fun metersPerPixel(lat: Double, z: Int): Double = 156543.03392 * cos(lat * PI / 180.0) / (1 shl z)

    /** The highest zoom (≤ [MAX_Z]) at which the box [s]..[n] × [w]..[e] fits in [maxPx] × [maxPx] pixels. */
    fun zoomToFit(s: Double, w: Double, n: Double, e: Double, maxPx: Int): Int {
        for (z in MAX_Z downTo 1) {
            val wPx = px(e, z) - px(w, z); val hPx = py(s, z) - py(n, z)
            if (wPx <= maxPx && hPx <= maxPx) return z
        }
        return 1
    }

    // ---------------------------------------------------------------- hillshade

    /**
     * How lit a slope is, 0 (in its own shadow) … 1 (facing the light): the slope's normal against a light from [azDeg] (clockwise from
     * north; 315 = north-west, as on paper maps) and [altDeg] above the horizon. [dzdx] = metres up per metre east, [dzdn] = per metre
     * north. Flat ground gives sin(altitude) (0.71 at 45°).
     */
    fun hillshade(dzdx: Double, dzdn: Double, azDeg: Double = 315.0, altDeg: Double = 45.0): Double {
        val a = azDeg * PI / 180.0; val h = altDeg * PI / 180.0
        val lx = sin(a) * cos(h); val ly = cos(a) * cos(h); val lz = sin(h)
        val nx = -dzdx; val ny = -dzdn
        val len = sqrt(nx * nx + ny * ny + 1.0)
        return ((nx * lx + ny * ly + lz) / len).coerceIn(0.0, 1.0)
    }

    /**
     * The shade of cell ([i], [j]) of a [w] × [h] grid of heights [e] (row 0 = north) with [mpp] metres per cell, slopes from the
     * neighbours (central differences; edges use the cell itself). [zf] exaggerates the relief so gentle hills still show.
     */
    fun shadeAt(e: FloatArray, w: Int, h: Int, i: Int, j: Int, mpp: Double, zf: Double = 1.6): Double {
        val c = e[j * w + i]
        fun v(k: Int): Float { val x = e[k]; return if (x.isNaN()) c else x }
        val l = v(j * w + max(0, i - 1)); val r = v(j * w + min(w - 1, i + 1))
        val u = v(max(0, j - 1) * w + i); val d = v(min(h - 1, j + 1) * w + i)
        val dx = (if (i in 1 until w - 1) 2 else 1) * mpp
        val dy = (if (j in 1 until h - 1) 2 else 1) * mpp
        return hillshade(zf * (r - l) / dx, zf * (u - d) / dy)
    }

    // ---------------------------------------------------------------- colours

    /** Height colours (option A): green low → olive → tan → pale high, [t] 0..1 across the area's own range. */
    private val STOPS = doubleArrayOf(0.0, 0.35, 0.62, 0.85, 1.0)
    private val COLS = intArrayOf(0xFF2C5A38.toInt(), 0xFF5E7E46.toInt(), 0xFFA48E62.toInt(), 0xFFD2C4A4.toInt(), 0xFFF1EDE2.toInt())
    /** Plain shading (option B, height colours off): one grey-green. */
    const val PLAIN = 0xFF7C8C84.toInt()

    fun heightColour(t: Double): Int {
        val x = t.coerceIn(0.0, 1.0)
        for (k in 1 until STOPS.size) if (x <= STOPS[k]) return mix(COLS[k - 1], COLS[k], (x - STOPS[k - 1]) / (STOPS[k] - STOPS[k - 1]))
        return COLS.last()
    }

    fun mix(a: Int, b: Int, f: Double): Int {
        val ff = f.coerceIn(0.0, 1.0)
        fun ch(s: Int) = (((a shr s) and 0xFF) * (1 - ff) + ((b shr s) and 0xFF) * ff).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** [base] lit by hillshade [shade] (0..1): flat ground (0.71) keeps about its colour, slopes away from the light go dark. */
    fun lit(base: Int, shade: Double): Int {
        val f = (0.30 + 1.0 * shade).coerceIn(0.0, 1.35)
        fun ch(s: Int) = (((base shr s) and 0xFF) * f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    // ---------------------------------------------------------------- contours

    /** Contour spacing for an area whose heights span [rangeM]: (every, brighter every) in metres. 50 / 200 m in the hills. */
    fun contourStep(rangeM: Double): Pair<Double, Double> = when {
        rangeM <= 60 -> 5.0 to 25.0
        rangeM <= 150 -> 10.0 to 50.0
        rangeM <= 500 -> 20.0 to 100.0
        else -> 50.0 to 200.0
    }

    /**
     * The contour crossed between a cell ([e]) and its right ([eR]) and lower ([eD]) neighbours, as its height in metres, or null when
     * no multiple of [step] lies between them.
     */
    fun contourCrossed(e: Float, eR: Float, eD: Float, step: Double): Double? {
        val k = floor(e / step)
        val kr = floor(eR / step); val kd = floor(eD / step)
        if (k == kr && k == kd) return null
        return max(k, max(kr, kd)) * step
    }

    fun isMajor(level: Double, major: Double): Boolean = abs(level / major - Math.rint(level / major)) < 1e-6

    private fun abs(v: Double) = if (v < 0) -v else v
}

/**
 * A grid of heights in web-map pixels at zoom [z]: cell (0, 0) is global pixel ([x0], [y0]). Built from tiles by [TerrainTiles];
 * pure so the sampling can be tested.
 */
class ElevGrid(val z: Int, val x0: Int, val y0: Int, val w: Int, val h: Int, val e: FloatArray) {
    val lo: Float by lazy { e.filter { !it.isNaN() }.minOrNull() ?: 0f }
    val hi: Float by lazy { e.filter { !it.isNaN() }.maxOrNull() ?: 0f }

    /** Height at [lat], [lon] (bilinear), or null outside the grid. */
    fun at(lat: Double, lon: Double): Double? {
        val fx = Terrain.px(lon, z) - x0 - 0.5; val fy = Terrain.py(lat, z) - y0 - 0.5
        if (fx < -0.5 || fy < -0.5 || fx > w - 0.5 || fy > h - 0.5) return null
        val i = floor(fx).toInt().coerceIn(0, w - 1); val j = floor(fy).toInt().coerceIn(0, h - 1)
        val i1 = min(w - 1, i + 1); val j1 = min(h - 1, j + 1)
        val tx = (fx - i).coerceIn(0.0, 1.0); val ty = (fy - j).coerceIn(0.0, 1.0)
        val a = e[j * w + i]; val b = e[j * w + i1]; val c = e[j1 * w + i]; val d = e[j1 * w + i1]
        if (a.isNaN() || b.isNaN() || c.isNaN() || d.isNaN()) return listOf(a, b, c, d).firstOrNull { !it.isNaN() }?.toDouble()
        return (a * (1 - tx) * (1 - ty) + b * tx * (1 - ty) + c * (1 - tx) * ty + d * tx * ty)
    }
}

/** The relief picture of an [ElevGrid] (pure, one ARGB int per cell): hillshade, height colours (option A) or plain, and contours. */
object ReliefPaint {
    /** Where a tile is missing: the map's background. */
    const val MISSING = 0xFF19211D.toInt()

    /** [lat] sets the metres per cell; [lo]..[hi] the colour range (the area's own lowest and highest). */
    fun pixels(g: ElevGrid, lat: Double, colours: Boolean, contours: Boolean): IntArray {
        val mpp = Terrain.metersPerPixel(lat, g.z)
        val lo = g.lo.toDouble(); val hi = g.hi.toDouble()
        val range = (hi - lo).coerceAtLeast(1.0)
        val (minor, major) = Terrain.contourStep(range)
        val out = IntArray(g.w * g.h)
        val e = g.e
        for (j in 0 until g.h) for (i in 0 until g.w) {
            val k = j * g.w + i
            val v = e[k]
            if (v.isNaN()) { out[k] = MISSING; continue }
            val base = if (colours) Terrain.heightColour((v - lo) / range) else Terrain.PLAIN
            var c = Terrain.lit(base, Terrain.shadeAt(e, g.w, g.h, i, j, mpp))
            if (contours && i < g.w - 1 && j < g.h - 1) {
                val r = e[k + 1]; val d = e[k + g.w]
                if (!r.isNaN() && !d.isNaN()) Terrain.contourCrossed(v, r, d, minor)?.let { lv ->
                    c = Terrain.mix(c, 0xFFFFFFFF.toInt(), if (Terrain.isMajor(lv, major)) 0.55 else 0.25)
                }
            }
            out[k] = c
        }
        return out
    }
}
