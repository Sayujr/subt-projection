package dev.subt.trainingwidget

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Live metrics Wattson works out itself (pure, unit-tested):
 *  - DFA alpha 1 from the H10's RR intervals (every [DFA_EVERY_SEC] s over the last [DFA_WINDOW_MS] of beats).
 *  - Breathing rate, experimental, from the respiratory sinus arrhythmia in the RR intervals.
 *  - Chest estimates, experimental, from the H10's accelerometer: footstrikes (cadence cross-check), ground time, vertical oscillation and
 *    vertical ratio ("bounce": oscillation / step length, needs Stryd speed).
 * None of these are Stryd's own numbers; they are labelled as Wattson's estimates wherever they are shown or sent.
 */
object WattsonMetrics {
    const val DFA_EVERY_SEC = 5
    const val DFA_WINDOW_MS = 120_000
    const val RR_MIN = 300
    const val RR_MAX = 2000
    /** A beat differing from the local median by more than this share is an artifact. */
    const val RR_DEV = 0.20
    const val MEDIAN_HALF = 5
    const val BOX_MIN = 4
    const val BOX_MAX = 16
    /** Fewer clean beats than this, or more artifacts than [MAX_ARTIFACT], gives no alpha 1. */
    const val MIN_BEATS = 80
    const val MAX_ARTIFACT = 0.15

    /** The trailing beats that fit in [windowMs]. */
    fun lastWindow(rr: List<Int>, windowMs: Int): List<Int> {
        var sum = 0; var k = rr.size
        while (k > 0 && sum + rr[k - 1] <= windowMs) { sum += rr[k - 1]; k-- }
        return rr.subList(k, rr.size)
    }

    private fun median(v: List<Int>): Double {
        val s = v.sorted(); val n = s.size
        return if (n % 2 == 1) s[n / 2].toDouble() else (s[n / 2 - 1] + s[n / 2]) / 2.0
    }

    /** Drops RR outside [RR_MIN]..[RR_MAX] ms, then beats more than [RR_DEV] off the median of the [MEDIAN_HALF] beats either side. */
    fun cleanRr(rr: List<Int>): List<Double> {
        val inRange = rr.filter { it in RR_MIN..RR_MAX }
        val out = ArrayList<Double>(inRange.size)
        for (i in inRange.indices) {
            val win = inRange.subList(maxOf(0, i - MEDIAN_HALF), minOf(inRange.size, i + MEDIAN_HALF + 1))
            val med = median(win)
            if (abs(inRange[i] - med) <= RR_DEV * med) out += inRange[i].toDouble()
        }
        return out
    }

    /** Short-term DFA scaling exponent (box sizes [BOX_MIN]..[BOX_MAX] beats) or null when the data are too few or too noisy. */
    fun dfaAlpha1(rrMs: List<Int>): Double? {
        if (rrMs.isEmpty()) return null
        val x = cleanRr(rrMs)
        if (x.size < MIN_BEATS || 1.0 - x.size.toDouble() / rrMs.size > MAX_ARTIFACT) return null
        return dfa(x, BOX_MIN, BOX_MAX)
    }

    /** Detrended fluctuation analysis over box sizes [nMin]..[nMax]: the slope of log F(n) on log n. */
    fun dfa(x: List<Double>, nMin: Int, nMax: Int): Double? {
        val mean = x.average()
        val y = DoubleArray(x.size)
        var acc = 0.0
        for (i in x.indices) { acc += x[i] - mean; y[i] = acc }
        val lx = ArrayList<Double>(); val ly = ArrayList<Double>()
        for (n in nMin..nMax) {
            val boxes = y.size / n
            if (boxes < 2) continue
            var sq = 0.0
            for (b in 0 until boxes) {
                val o = b * n
                // least-squares line through y[o..o+n-1] against t = 0..n-1
                var st = 0.0; var sy = 0.0; var stt = 0.0; var sty = 0.0
                for (t in 0 until n) { val v = y[o + t]; st += t; sy += v; stt += t.toDouble() * t; sty += t * v }
                val den = n * stt - st * st
                val slope = if (den == 0.0) 0.0 else (n * sty - st * sy) / den
                val icpt = (sy - slope * st) / n
                for (t in 0 until n) { val r = y[o + t] - (icpt + slope * t); sq += r * r }
            }
            val f = sqrt(sq / (boxes * n))
            if (f > 0) { lx += log10(n.toDouble()); ly += log10(f) }
        }
        if (lx.size < 3) return null
        return slope(lx, ly)
    }

    private fun slope(x: List<Double>, y: List<Double>): Double {
        val mx = x.average(); val my = y.average()
        var num = 0.0; var den = 0.0
        for (i in x.indices) { num += (x[i] - mx) * (y[i] - my); den += (x[i] - mx) * (x[i] - mx) }
        return if (den == 0.0) 0.0 else num / den
    }

    // ------------------------------------------------------------------ breathing (experimental)

    const val BREATH_WINDOW_MS = 60_000
    const val BREATH_FS = 4.0
    /** Breaths per minute searched (running breathing can reach 60+, but RSA fades at high rates). */
    const val BREATH_MIN = 8.0
    const val BREATH_MAX = 60.0

    /**
     * Breathing rate (breaths / min), experimental: the RR tachogram resampled at [BREATH_FS] Hz, detrended, and the strongest frequency in
     * [BREATH_MIN]..[BREATH_MAX] per minute. Needs clean beats; null otherwise. The beat rate must be over twice the breathing rate to see it.
     */
    fun breathRateExperimental(rrMs: List<Int>): Double? {
        val x = cleanRr(lastWindow(rrMs, BREATH_WINDOW_MS))
        if (x.size < 30) return null
        // beat times (s) and the RR at each beat
        val t = DoubleArray(x.size); var acc = 0.0
        for (i in x.indices) { acc += x[i] / 1000.0; t[i] = acc }
        val n = ((t.last() - t.first()) * BREATH_FS).toInt()
        if (n < 64) return null
        val s = DoubleArray(n)
        var k = 0
        for (j in 0 until n) {
            val tt = t.first() + j / BREATH_FS
            while (k < t.size - 2 && t[k + 1] < tt) k++
            val f = ((tt - t[k]) / (t[k + 1] - t[k])).coerceIn(0.0, 1.0)
            s[j] = x[k] + f * (x[k + 1] - x[k])
        }
        detrend(s)
        val beatHz = 1000.0 / x.average()
        val hiHz = minOf(BREATH_MAX / 60.0, beatHz / 2 * 0.95)
        var bestF = 0.0; var bestP = 0.0
        var f = BREATH_MIN / 60.0
        while (f <= hiHz) {
            var re = 0.0; var im = 0.0
            for (j in 0 until n) { val a = 2 * PI * f * j / BREATH_FS; re += s[j] * cos(a); im -= s[j] * sin(a) }
            val p = re * re + im * im
            if (p > bestP) { bestP = p; bestF = f }
            f += 0.005
        }
        return if (bestF > 0) bestF * 60.0 else null
    }

    private fun detrend(s: DoubleArray) {
        val n = s.size
        val mt = (n - 1) / 2.0; val my = s.average()
        var num = 0.0; var den = 0.0
        for (i in 0 until n) { num += (i - mt) * (s[i] - my); den += (i - mt) * (i - mt) }
        val b = if (den == 0.0) 0.0 else num / den
        for (i in 0 until n) s[i] -= my + b * (i - mt)
    }

    // ------------------------------------------------------------------ chest (experimental)

    /** Estimates from one stretch of H10 accelerometer data. */
    data class Chest(val cadenceSpm: Double, val gctMs: Double, val voCm: Double, val bounce: Double?)

    const val CHEST_EVERY_SEC = 5
    const val CHEST_WINDOW_SEC = 10
    private const val G = 9.80665
    /** Steps closer than this (s) are one step (240 spm max). */
    private const val MIN_STEP_S = 0.25
    private const val MAX_STEP_S = 0.6

    /**
     * Experimental chest estimates from accelerometer samples in mg ([x], [y], [z] same length) at [fs] Hz. The vertical axis is the one
     * carrying gravity. Footstrikes are the vertical acceleration peaks; ground time is the part of each step pushing more than 1 g; vertical
     * oscillation is the double integral of the vertical acceleration with the drift removed step by step; "bounce" is the vertical ratio
     * (oscillation / step length, %) when [speedMps] is known. Null when no steady stepping is found.
     */
    fun chestExperimental(x: ShortArray, y: ShortArray, z: ShortArray, fs: Double, speedMps: Double?): Chest? {
        val n = minOf(x.size, y.size, z.size)
        if (n < fs * 4) return null
        val axes = listOf(x, y, z)
        val means = axes.map { a -> (0 until n).sumOf { a[it].toDouble() } / n }
        val vi = means.indices.maxByOrNull { abs(means[it]) } ?: return null
        val gm = means[vi]
        if (abs(gm) < 500) return null   // no axis carries gravity: not worn upright
        val sign = if (gm > 0) 1.0 else -1.0
        // vertical acceleration in g, gravity = +1
        val v = DoubleArray(n) { axes[vi][it] * sign / 1000.0 }
        // light smoothing (about 40 ms) before peak picking
        val w = maxOf(1, (fs * 0.04).toInt())
        val sm = DoubleArray(n) { i -> var s = 0.0; var c = 0; for (k in maxOf(0, i - w)..minOf(n - 1, i + w)) { s += v[k]; c++ }; s / c }
        val mean = sm.average()
        val sd = sqrt(sm.sumOf { (it - mean) * (it - mean) } / n)
        if (sd < 0.15) return null
        val thr = mean + 0.5 * sd
        val minGap = (MIN_STEP_S * fs).toInt()
        val peaks = ArrayList<Int>()
        for (i in 1 until n - 1) {
            if (sm[i] < thr || sm[i] < sm[i - 1] || sm[i] < sm[i + 1]) continue
            if (peaks.isNotEmpty() && i - peaks.last() < minGap) { if (sm[i] > sm[peaks.last()]) peaks[peaks.lastIndex] = i; continue }
            peaks += i
        }
        if (peaks.size < 4) return null
        val gaps = peaks.zipWithNext { a, b -> (b - a) / fs }.filter { it in MIN_STEP_S..MAX_STEP_S }
        if (gaps.size < 3) return null
        val stepS = gaps.sorted()[gaps.size / 2]
        val cadence = 60.0 / stepS
        // per step: ground time (share of samples over 1 g, the mean) and vertical oscillation (double integral, drift removed)
        val gcts = ArrayList<Double>(); val vos = ArrayList<Double>()
        for (p in 0 until peaks.size - 1) {
            val a0 = peaks[p]; val a1 = peaks[p + 1]
            val len = a1 - a0
            if (len / fs !in MIN_STEP_S..MAX_STEP_S) continue
            // start each step half a step before its peak, so the contact phase is whole
            val s0 = a0 - len / 2; val s1 = a1 - len / 2
            if (s0 < 0 || s1 > n) continue
            var over = 0
            for (k in s0 until s1) if (v[k] > 1.0) over++
            gcts += over / fs * 1000.0
            vos += oscillationCm(v, s0, s1, fs)
        }
        if (gcts.isEmpty()) return null
        val gct = gcts.sorted()[gcts.size / 2]
        val vo = vos.sorted()[vos.size / 2]
        val stepLenCm = speedMps?.takeIf { it > 0.5 }?.let { it * stepS * 100.0 }
        return Chest(cadence, gct, vo, stepLenCm?.let { vo / it * 100.0 })
    }

    /** Peak-to-peak vertical displacement (cm) over one step [s0]..[s1) of vertical acceleration [v] (g, gravity +1). */
    fun oscillationCm(v: DoubleArray, s0: Int, s1: Int, fs: Double): Double {
        val m = s1 - s0
        if (m < 3) return 0.0
        val dt = 1.0 / fs
        var am = 0.0; for (k in s0 until s1) am += v[k]; am /= m
        val vel = DoubleArray(m)
        var u = 0.0
        for (k in 0 until m) { u += (v[s0 + k] - am) * G * dt; vel[k] = u }
        val vm = vel.average()
        val pos = DoubleArray(m)
        var z = 0.0
        for (k in 0 until m) { z += (vel[k] - vm) * dt; pos[k] = z }
        // remove the linear drift so the step starts and ends at the same height
        val drift = (pos[m - 1] - pos[0]) / (m - 1)
        var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
        for (k in 0 until m) { val p = pos[k] - drift * k; if (p < lo) lo = p; if (p > hi) hi = p }
        return (hi - lo) * 100.0
    }
}
