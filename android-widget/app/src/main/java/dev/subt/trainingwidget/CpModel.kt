package dev.subt.trainingwidget

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * What an effort would do to your Stryd CP. Stryd doesn't publish its formula, so this is an estimate: critical power curves
 * (P = CP + W' / t) fitted to your best power at each length over 90 days, in many ways at once; the ways that match your own Stryd CP
 * readings are kept and their middle is used. Pure.
 */
object CpModel {
    /** The lengths the curves are read at, in seconds. */
    val T: List<Int> = (120..1260 step 30).toList()
    /** Efforts longer than this aren't in the model. */
    const val LONGEST = 1200
    /** A way counts when it is within this many watts of every reading. */
    const val CLOSE = 5.0
    const val MIN_READINGS = 4

    /** Best power at each of [T], and the activity each came from. */
    class Curve(val w: DoubleArray, val ids: List<String?>) {
        fun at(sec: Int): Double = w[T.indexOfLast { it <= sec }.coerceAtLeast(0)]
        fun idAt(sec: Int): String? = ids.getOrNull(T.indexOfLast { it <= sec }.coerceAtLeast(0))
        /** The same curve after holding [watts] for [sec]. */
        fun with(sec: Int, watts: Double) = Curve(DoubleArray(w.size) { if (T[it] <= sec) max(w[it], watts) else w[it] }, ids)
        fun toJson(): JSONObject = JSONObject().put("w", org.json.JSONArray(w.toList())).put("i", org.json.JSONArray(ids.map { it ?: "" }))
        companion object {
            fun of(secs: List<Int>, watts: List<Double>, ids: List<String?>): Curve? {
                if (secs.isEmpty() || secs.size != watts.size || secs.last() < T.last()) return null
                val k = T.map { t -> secs.indexOfLast { it <= t }.coerceAtLeast(0) }
                return Curve(DoubleArray(T.size) { watts[k[it]] }, k.map { ids.getOrNull(it) }).takeIf { c -> c.w.all { it > 0 } }
            }
            fun fromJson(o: JSONObject): Curve { val w = o.getJSONArray("w"); val i = o.getJSONArray("i")
                return Curve(DoubleArray(w.length()) { w.getDouble(it) }, (0 until i.length()).map { i.getString(it).ifEmpty { null } }) }
        }
    }
    class Reading(val date: String, val cp: Double, val curve: Curve)

    private val SETS: List<IntArray> = listOf(
        T.filter { it in 180..1200 && it % 60 == 0 }, listOf(180, 300, 420, 540, 660, 780, 900, 1020, 1200), listOf(180, 240, 300, 420, 540, 720, 960, 1200),
        listOf(120, 180, 270, 390, 540, 720, 960, 1200), listOf(180, 300, 600, 720, 1200), listOf(180, 240, 360, 480, 600, 720, 900, 1200)).map { it.toIntArray() }
    private val UPS = doubleArrayOf(1.0, 2.0, 3.0, 5.0, 10.0, 20.0, 50.0, 100.0)
    private val TAUS = doubleArrayOf(0.0, 15.0, 30.0, 60.0, 90.0, 120.0)

    /** One way of fitting: which lengths, how much more a best above the curve counts than one below it, and a time shift. */
    class Way(val set: IntArray, val up: Double, val tau: Double) { var worst = 0.0; var rms = 0.0 }

    /** CP and W' (kJ) by least squares, points above the curve weighted [Way.up]. */
    fun fit(c: Curve, m: Way): Pair<Double, Double> {
        val n = m.set.size
        val x = DoubleArray(n) { 1000 / (m.set[it] + m.tau) }; val y = DoubleArray(n) { c.w[(m.set[it] - 120) / 30] }
        val w = DoubleArray(n) { 1.0 }; var cp = 0.0; var wp = 0.0
        for (k in 0 until 60) {
            var s = 0.0; var sx = 0.0; var sy = 0.0; var sxx = 0.0; var sxy = 0.0
            for (i in 0 until n) { s += w[i]; sx += w[i] * x[i]; sy += w[i] * y[i]; sxx += w[i] * x[i] * x[i]; sxy += w[i] * x[i] * y[i] }
            val den = s * sxx - sx * sx
            wp = (s * sxy - sx * sy) / den; cp = (sy - wp * sx) / s
            var same = true
            for (i in 0 until n) { val v = if (y[i] - cp - wp * x[i] > 0) m.up else 1.0; if (v != w[i]) { w[i] = v; same = false } }
            if (same) break
        }
        return cp to wp
    }

    fun median(l: List<Double>): Double = l.sorted().let { if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2 }

    /** Null with fewer than [MIN_READINGS] readings of your Stryd CP. */
    fun build(r: List<Reading>, now: Curve, cpNow: Double): Model? {
        if (r.size < MIN_READINGS) return null
        val all = SETS.flatMap { s -> UPS.flatMap { u -> TAUS.map { Way(s, u, it) } } }
        for (m in all) { val e = r.map { fit(it.curve, m).first - it.cp }; m.worst = e.maxOf { abs(it) }; m.rms = sqrt(e.sumOf { it * it } / e.size) }
        val close = all.filter { it.worst <= CLOSE }
        val use = close.ifEmpty { all.sortedBy { it.rms }.take(25) }
        return Model(use, now, cpNow, r.size, median(use.map { it.worst }))
    }

    class Model(private val ways: List<Way>, now: Curve, val cpNow: Double, val readings: Int, /** how far off the worst reading typically is, W */ val off: Double) {
        private val base = ways.map { fit(it = it, c = now) }
        private fun fit(c: Curve, it: Way) = CpModel.fit(c, it).first
        private fun diffs(c: Curve) = ways.mapIndexed { i, m -> fit(c, m) - base[i] }
        /** Your Stryd CP with this curve. */
        fun cp(c: Curve): Double = cpNow + median(diffs(c))
        /** How much [b] is worth over [a], watts of CP. */
        fun gain(a: Curve, b: Curve): Double = median(ways.map { fit(b, it) - fit(a, it) })
        /** The middle 70% of the ways. */
        fun range(a: Curve, b: Curve): Pair<Double, Double> = ways.map { fit(b, it) - fit(a, it) }.sorted().let { it[((it.size - 1) * 0.15).toInt()] to it[((it.size - 1) * 0.85).toInt()] }
        /** What the fitted curves say you can already hold for [sec]. */
        fun holds(c: Curve, sec: Int): Double = median(ways.map { m -> CpModel.fit(c, m).let { (cp, w) -> cp + 1000 * w / (sec + m.tau) } })
    }

    /** "+4.7", "−0.3", "0". */
    fun signed(v: Double): String = if (abs(v) < 0.05) "0" else (if (v > 0) "+" else "−") + String.format(java.util.Locale.US, "%.1f", abs(v))
}
