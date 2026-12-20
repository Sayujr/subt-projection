package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Running mechanics (pure, no Android; unit-tested with made-up numbers).
 *
 * Each run's Stryd streams (from intervals.icu) are boiled down once to a small [Run]: averages per 5 W power bin on flat ground
 * (the first 10 minutes and walking left out), the first and last 20% of the run at matched power, ground time per minute and a few
 * counts. Scores compare runs at the same power (within ±5% of your usual steady power) and rank them against your own last 90 days:
 * nobody else's data is used. Treadmill runs never mix into outdoor scores.
 */
object MechMath {
    /**
     * The metrics kept per sample. DF = duty factor in points: ground time (s) × cadence (steps/min) ÷ 60 × 100. FPR = intervals.icu's
     * StrydFormPowerRatio in %, AIR = its StrydAirPowerPct (%): read as recorded, never worked out here.
     */
    enum class M(val key: String) { PWR("p"), GCT("g"), VO("v"), LSS("l"), FP("f"), ILR("i"), CAD("c"), SPD("s"), DF("d"), HR("h"), FPR("r"), AIR("a") }

    const val BIN_W = 5
    /** "Same power": within ±5%. */
    const val MATCH = 0.05
    /** Flat: under 1% slope (where the slope is known). */
    const val FLAT = 1.0
    /** The first 10 minutes are left out of the per-power averages. */
    const val SKIP_SEC = 600.0
    /** Walking and stops are left out: under 140 steps a minute or under 1.5 m/s. */
    const val WALK_SPM = 140.0
    const val MIN_SPEED = 1.5
    /** A metric needs this many seconds in the power band to count for a run. */
    const val MIN_SECS = 120.0
    /** Late-run drift needs a run of 40 min+ and 60 s+ of matched power at each end. */
    const val DRIFT_MIN_RUN = 2400.0
    const val DRIFT_MIN_SECS = 60.0
    /** Scores need 6+ runs with the metric in the 90 days. */
    const val MIN_RUNS = 6
    const val BASE_DAYS = 90L
    const val WINDOW_DAYS = 14L

    // ======================================================================== sums

    /** Time-weighted sums per metric (seconds as weights). */
    class Agg(val sum: DoubleArray = DoubleArray(M.entries.size), val secs: DoubleArray = DoubleArray(M.entries.size)) {
        fun add(m: M, v: Double?, w: Double) { if (v == null || v.isNaN() || w <= 0) return; sum[m.ordinal] += v * w; secs[m.ordinal] += w }
        fun mean(m: M, minSecs: Double = 1.0): Double? = if (secs[m.ordinal] >= minSecs && secs[m.ordinal] > 0) sum[m.ordinal] / secs[m.ordinal] else null
        fun secsOf(m: M) = secs[m.ordinal]
        fun plus(o: Agg): Agg = Agg(DoubleArray(sum.size) { sum[it] + o.sum[it] }, DoubleArray(secs.size) { secs[it] + o.secs[it] })
        val time: Double get() = secs[M.PWR.ordinal]
        companion object { fun of(list: Collection<Agg>): Agg = list.fold(Agg()) { a, b -> a.plus(b) } }
    }

    // ======================================================================== streams

    /** One run's 1-s streams, units fixed: watts, steps/min, m/s, slope %, ground time ms, vertical oscillation cm, kN/m, W, BW/s, bpm. */
    class Streams(
        val time: List<Double?>, val watts: List<Double?>, val cad: List<Double?>, val speed: List<Double?>, val grade: List<Double?>,
        val gct: List<Double?>, val vo: List<Double?>, val lss: List<Double?>, val fp: List<Double?>, val ilr: List<Double?>,
        val hr: List<Double?> = emptyList(),
        /** intervals.icu's own Stryd numbers when recorded: form power ratio (%), air power (%), temperature (°C), humidity (%). */
        val fpr: List<Double?> = emptyList(), val air: List<Double?> = emptyList(), val temp: List<Double?> = emptyList(), val hum: List<Double?> = emptyList(),
    ) {
        val size: Int get() = watts.size
        fun hasStryd() = listOf(gct, vo, lss, fp, ilr).any { l -> l.any { it != null && it > 0 } }
    }

    fun median(v: List<Double>): Double? {
        if (v.isEmpty()) return null
        val s = v.sorted(); val n = s.size
        return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2
    }

    /** Fixes units by size: cadence per foot (under 120) doubled, ground time in seconds (under 5) to ms, oscillation in mm (over 30) to cm. */
    fun normalize(
        time: List<Double?>, watts: List<Double?>, cadRaw: List<Double?>, speed: List<Double?>, grade: List<Double?>,
        gct: List<Double?>, vo: List<Double?>, lss: List<Double?>, fp: List<Double?>, ilr: List<Double?>, hr: List<Double?> = emptyList(),
        fpr: List<Double?> = emptyList(), air: List<Double?> = emptyList(), temp: List<Double?> = emptyList(), hum: List<Double?> = emptyList(),
    ): Streams {
        fun pos(l: List<Double?>) = l.map { v -> v?.takeIf { it > 0 && !it.isNaN() } }
        val cm = median(pos(cadRaw).filterNotNull().filter { it > 30 })
        val cad = if (cm != null && cm < 120) pos(cadRaw).map { it?.times(2) } else pos(cadRaw)
        val gm = median(pos(gct).filterNotNull())
        val g = if (gm != null && gm < 5) pos(gct).map { it?.times(1000) } else pos(gct)
        val vm = median(pos(vo).filterNotNull())
        val v = if (vm != null && vm > 30) pos(vo).map { it?.div(10) } else pos(vo)
        // form power ratio comes as a ratio (0.35): kept in % like the rest of the page
        val rm = median(pos(fpr).filterNotNull())
        val r = if (rm != null && rm < 1.5) pos(fpr).map { it?.times(100) } else pos(fpr)
        val tc = temp.map { t -> t?.takeIf { !it.isNaN() && it > -40 && it < 60 } }
        return Streams(time, watts, cad, speed, grade, g, v, pos(lss), pos(fp), pos(ilr), hr, r, pos(air), tc, pos(hum))
    }

    /** Duty factor in points from ground time (ms) and steps a minute: GCT (s) × cadence ÷ 60 × 100. */
    fun dutyFactor(gctMs: Double?, spm: Double?): Double? {
        if (gctMs == null || spm == null || gctMs <= 0 || spm <= 0) return null
        return gctMs / 1000.0 * spm / 60.0 * 100.0
    }

    /** Seconds each sample stands for (gaps in the time stream capped at 5 s). */
    fun weights(time: List<Double?>, n: Int): DoubleArray = DoubleArray(n) { i ->
        val t = time.getOrNull(i); val p = time.getOrNull(i - 1)
        if (i == 0 || t == null || p == null) 1.0 else (t - p).coerceIn(0.0, 5.0)
    }

    internal fun isMoving(s: Streams, i: Int): Boolean = moving(s, i)
    internal fun isFlat(s: Streams, i: Int): Boolean = flat(s, i)

    private fun moving(s: Streams, i: Int): Boolean {
        val c = s.cad.getOrNull(i); val v = s.speed.getOrNull(i); val p = s.watts.getOrNull(i)
        if (p == null || p <= 0) return false
        if (c != null && c < WALK_SPM) return false
        if (v != null && v < MIN_SPEED) return false
        return c != null || v != null
    }

    private fun flat(s: Streams, i: Int): Boolean { val g = s.grade.getOrNull(i) ?: return true; return abs(g) < FLAT }

    private fun addSample(a: Agg, s: Streams, i: Int, w: Double) {
        a.add(M.PWR, s.watts.getOrNull(i), w)
        a.add(M.GCT, s.gct.getOrNull(i), w); a.add(M.VO, s.vo.getOrNull(i), w); a.add(M.LSS, s.lss.getOrNull(i), w)
        a.add(M.FP, s.fp.getOrNull(i), w); a.add(M.ILR, s.ilr.getOrNull(i), w); a.add(M.CAD, s.cad.getOrNull(i), w)
        a.add(M.SPD, s.speed.getOrNull(i), w); a.add(M.HR, s.hr.getOrNull(i)?.takeIf { it > 0 }, w)
        a.add(M.DF, dutyFactor(s.gct.getOrNull(i), s.cad.getOrNull(i)), w)
        a.add(M.FPR, s.fpr.getOrNull(i), w); a.add(M.AIR, s.air.getOrNull(i), w)
    }

    /** Slope class: −2 down over 4%, −1 down 1–4%, 0 flat, 1 up 1–4%, 2 up over 4%. */
    fun slopeClass(g: Double): Int = when { g <= -4 -> -2; g <= -FLAT -> -1; g < FLAT -> 0; g < 4 -> 1; else -> 2 }

    // ======================================================================== one run

    /** One run boiled down (what the cache keeps). [cp]: CP around the run (W), [kg] body weight that day. */
    class Run(
        val id: String, val date: String, val name: String, val secs: Int, val treadmill: Boolean,
        val gearId: String? = null, val gearName: String? = null, val gearKm: Double? = null,
        val ef: Double? = null, val kg: Double? = null, val cp: Double? = null,
        val bins: Map<Int, Agg> = emptyMap(), val slopes: Map<Int, Agg> = emptyMap(),
        val early: Agg? = null, val late: Agg? = null,
        val gctMin: List<Double?> = emptyList(), val slipMin: Int? = null,
        val strides: Int = 0, val hasStryd: Boolean = false, val distanceM: Double? = null,
        /** An interval session (by its plan, its intervals); hill sprint steps marked in it; run averages of temperature (°C) and humidity (%); Stryd's CP field (W). */
        val structured: Boolean = false, val hills: Int = 0, val tempC: Double? = null, val humidity: Double? = null, val strydCp: Double? = null,
    ) {
        val day: LocalDate? get() = runCatching { LocalDate.parse(date.take(10)) }.getOrNull()

        /** Bins whose middle lies within ±5% of [p0], added up. */
        fun band(p0: Double): Agg = Agg.of(bins.filterKeys { k -> abs(binMid(k) - p0) <= p0 * MATCH }.values)

        /** [m] at [p0] (±5%), or null with under 2 min of it. */
        fun at(m: M, p0: Double): Double? = band(p0).mean(m, MIN_SECS)

        /** Form power as % of power at [p0]: intervals.icu's StrydFormPowerRatio when recorded, else form power ÷ power. */
        fun fpr(p0: Double): Double? {
            val b = band(p0)
            b.mean(M.FPR, MIN_SECS)?.let { return it }
            val f = b.mean(M.FP, MIN_SECS) ?: return null; val p = b.mean(M.PWR, MIN_SECS) ?: return null; return if (p > 0) f / p * 100 else null
        }

        /** Air power (% of power) at [p0], from intervals.icu's StrydAirPowerPct; null when not recorded. */
        fun air(p0: Double): Double? = band(p0).mean(M.AIR, MIN_SECS)

        /** Whether impact loading was recorded on this run. */
        val hasIlr: Boolean get() = bins.values.any { it.secsOf(M.ILR) > 0 }

        /** Running effectiveness at [p0]: speed (m/s) ÷ (power ÷ kg). */
        fun re(p0: Double, kgNow: Double?): Double? = effectiveness(band(p0).mean(M.SPD, MIN_SECS), band(p0).mean(M.PWR, MIN_SECS), kg ?: kgNow)

        fun dfDrift(): Double? = drift(early, late, M.DF)
        fun gctDrift(): Double? = drift(early, late, M.GCT)
        fun cadDrift(): Double? = drift(early, late, M.CAD)
        fun lssDriftPct(): Double? = driftPct(early, late, M.LSS)
        fun fprDrift(): Double? {
            val e = early ?: return null; val l = late ?: return null
            drift(e, l, M.FPR)?.let { return it }
            val ef = e.mean(M.FP, DRIFT_MIN_SECS); val ep = e.mean(M.PWR, DRIFT_MIN_SECS); val lf = l.mean(M.FP, DRIFT_MIN_SECS); val lp = l.mean(M.PWR, DRIFT_MIN_SECS)
            if (ef == null || ep == null || lf == null || lp == null || ep <= 0 || lp <= 0) return null
            return lf / lp * 100 - ef / ep * 100
        }
        /** A steady long run: 75 min+, not an interval session, not named like reps, a test or a race. */
        val isLong: Boolean get() = MechNext.isSteadyLong(secs, name, structured)
    }

    fun binOf(w: Double): Int = (w / BIN_W).toInt()
    fun binMid(k: Int): Double = k * BIN_W + BIN_W / 2.0

    fun drift(e: Agg?, l: Agg?, m: M): Double? {
        val a = e?.mean(m, DRIFT_MIN_SECS) ?: return null; val b = l?.mean(m, DRIFT_MIN_SECS) ?: return null
        return b - a
    }

    fun driftPct(e: Agg?, l: Agg?, m: M): Double? {
        val a = e?.mean(m, DRIFT_MIN_SECS) ?: return null; val b = l?.mean(m, DRIFT_MIN_SECS) ?: return null
        return if (a > 0) (b / a - 1) * 100 else null
    }

    /** Speed (m/s) ÷ (power W ÷ weight kg), or null. */
    fun effectiveness(speed: Double?, watts: Double?, kg: Double?): Double? {
        if (speed == null || watts == null || kg == null || watts <= 0 || kg <= 0 || speed <= 0) return null
        return speed / (watts / kg)
    }

    /**
     * The first and last 20% of the run's moving time, each kept only where the power is within ±5% of one shared power (the one that
     * leaves the most time at both ends) and the ground is flat (where the slope is known). Null when the run is under 40 min or either
     * end has under 60 s at that power.
     */
    fun ends(s: Streams, w: DoubleArray = weights(s.time, s.size)): Pair<Agg, Agg>? {
        val mov = (0 until s.size).filter { moving(s, it) }
        val total = mov.sumOf { w[it] }
        if (total < DRIFT_MIN_RUN) return null
        val first = ArrayList<Int>(); val last = ArrayList<Int>()
        var t = 0.0
        for (i in mov) {
            if (t < 0.2 * total && flat(s, i)) first += i
            if (t >= 0.8 * total && flat(s, i)) last += i
            t += w[i]
        }
        val pm = matchPower(first.map { s.watts[it]!! to w[it] }, last.map { s.watts[it]!! to w[it] }) ?: return null
        val e = Agg(); val l = Agg()
        for (i in first) if (abs(s.watts[i]!! - pm) <= pm * MATCH) addSample(e, s, i, w[i])
        for (i in last) if (abs(s.watts[i]!! - pm) <= pm * MATCH) addSample(l, s, i, w[i])
        if (e.time < DRIFT_MIN_SECS || l.time < DRIFT_MIN_SECS) return null
        return e to l
    }

    /** The power (5 W steps) whose ±5% window holds the most time at both ends (the smaller end counts); null under 60 s each. */
    fun matchPower(a: List<Pair<Double, Double>>, b: List<Pair<Double, Double>>): Double? {
        if (a.isEmpty() || b.isEmpty()) return null
        val lo = maxOf(a.minOf { it.first }, b.minOf { it.first }) * 0.95
        val hi = minOf(a.maxOf { it.first }, b.maxOf { it.first }) * 1.05
        if (hi < lo) return null
        var best: Double? = null; var bestT = 0.0; var bestOff = Double.MAX_VALUE
        var c = (lo / BIN_W).toInt() * BIN_W.toDouble()
        while (c <= hi + 1e-9) {
            if (c > 0) {
                val inA = a.filter { abs(it.first - c) <= c * MATCH }; val inB = b.filter { abs(it.first - c) <= c * MATCH }
                val ta = inA.sumOf { it.second }; val tb = inB.sumOf { it.second }
                val m = minOf(ta, tb)
                // ties: the power nearest the middle of the matched stretches
                val off = if (ta + tb > 0) abs((inA + inB).sumOf { it.first * it.second } / (ta + tb) - c) else Double.MAX_VALUE
                if (m > bestT + 1e-9 || (abs(m - bestT) <= 1e-9 && m > 0 && off < bestOff)) { bestT = m; best = c; bestOff = off }
            }
            c += BIN_W
        }
        return if (bestT >= DRIFT_MIN_SECS) best else null
    }

    /** Ground time per minute of moving, flat time (null where a minute has under 20 s of it). The page uses [MechNext.adjustedMinutes]. */
    fun perMinute(s: Streams, w: DoubleArray, values: List<Double?>): List<Double?> {
        val sum = HashMap<Int, Double>(); val n = HashMap<Int, Double>()
        var t = 0.0
        for (i in 0 until s.size) {
            if (!moving(s, i)) continue
            val m = (t / 60).toInt(); t += w[i]
            if (!flat(s, i)) continue
            val v = values.getOrNull(i) ?: continue
            sum[m] = (sum[m] ?: 0.0) + v * w[i]; n[m] = (n[m] ?: 0.0) + w[i]
        }
        val last = (t / 60).toInt()
        return (0..last).map { m -> val k = n[m] ?: 0.0; if (k >= 20) sum[m]!! / k else null }
    }

    /**
     * The minute ground time starts to slip: the baseline is minutes 10–20; the slip is the first minute from 20 on where both the next
     * 5 minutes and the 5 after them average 3%+ above it. Null when it never slips or the run is under 60 min.
     */
    fun slipPoint(perMin: List<Double?>, rise: Double = 0.03): Int? {
        if (perMin.size < 60) return null
        val base = perMin.subList(10, 20).filterNotNull().takeIf { it.size >= 5 }?.average() ?: return null
        fun avg(a: Int, b: Int): Double? = perMin.subList(a.coerceAtMost(perMin.size), b.coerceAtMost(perMin.size)).filterNotNull().takeIf { it.size >= 3 }?.average()
        for (m in 20..perMin.size - 10) {
            val x = avg(m, m + 5) ?: continue; val y = avg(m + 5, m + 10) ?: continue
            if (x >= base * (1 + rise) && y >= base * (1 + rise)) return m
        }
        return null
    }

    /** Boils one run's streams down to a [Run]. */
    fun summarize(
        id: String, date: String, name: String, secs: Int, treadmill: Boolean, s: Streams,
        gearId: String? = null, gearName: String? = null, gearKm: Double? = null, ef: Double? = null, kg: Double? = null, cp: Double? = null,
        distanceM: Double? = null,
        /** Marked strides, hill sprints and interval session from the plan / intervals (null: none known). */
        marks: MechNext.Marks? = null, strydCp: Double? = null,
    ): Run {
        val w = weights(s.time, s.size)
        val bins = HashMap<Int, Agg>(); val slopes = HashMap<Int, Agg>()
        var t = 0.0
        for (i in 0 until s.size) {
            if (!moving(s, i)) continue
            val tt = t; t += w[i]
            if (tt < SKIP_SEC) continue
            val g = s.grade.getOrNull(i)
            if (g != null) addSample(slopes.getOrPut(slopeClass(g)) { Agg() }, s, i, w[i])
            if (!flat(s, i)) continue
            addSample(bins.getOrPut(binOf(s.watts[i]!!)) { Agg() }, s, i, w[i])
        }
        val e = ends(s, w)
        // ground time per minute adjusted for power (no gaps where power wandered); the slip point reads the same line
        val gm = MechNext.adjustedMinutes(s, w).first
        fun avg(l: List<Double?>): Double? = l.filterNotNull().takeIf { it.size >= 60 }?.average()
        return Run(id, date, name, secs, treadmill, gearId, gearName, gearKm, ef, kg, cp, bins, slopes, e?.first, e?.second,
            gm, slipPoint(gm), marks?.strides ?: 0, s.hasStryd(), distanceM,
            marks?.structured ?: false, marks?.hills ?: 0, avg(s.temp), avg(s.hum), strydCp)
    }

    // ======================================================================== the reference power

    /** Your usual steady outdoor power: the time-weighted median of the per-power bins (null without data). */
    fun refPower(runs: List<Run>): Double? {
        val t = HashMap<Int, Double>()
        for (r in runs) if (!r.treadmill) for ((k, a) in r.bins) t[k] = (t[k] ?: 0.0) + a.time
        val total = t.values.sum()
        if (total <= 0) return null
        var acc = 0.0
        for (k in t.keys.sorted()) { acc += t[k]!!; if (acc >= total / 2) return binMid(k) }
        return null
    }

    // ======================================================================== scores

    /** One part of an attribute's score: a per-run value, and whether higher is better. */
    class Part(val label: String, val higherBetter: Boolean, val value: (Run, Double, Double?) -> Double?)

    enum class Attr(val label: String, val protect: Boolean, val perform: Boolean, val grade: String, val source: String) {
        HOLD("Hold", true, true, "C", "Late-run stiffness, ground time, duty factor drift"),
        SPRING("Spring", false, true, "A", "Leg spring stiffness"),
        BOUNCE("Bounce", false, true, "A", "Vertical oscillation"),
        IMPACT("Impact", true, false, "B", "Impact loading rate"),
        LANDING("Landing", true, false, "B", "Cadence at same power"),
        EFFICIENCY("Efficiency", false, true, "C", "Speed ÷ W/kg");

        companion object {
            /** The five on the radar, clockwise from the top. */
            val RADAR = listOf(HOLD, SPRING, BOUNCE, IMPACT, LANDING)
            /** The order of the Trends list. */
            val TRENDS = listOf(IMPACT, LANDING, HOLD, BOUNCE, SPRING, EFFICIENCY)
        }
    }

    fun parts(a: Attr): List<Part> = when (a) {
        Attr.IMPACT -> listOf(Part("Impact loading rate", false) { r, p0, _ -> r.at(M.ILR, p0) })
        Attr.LANDING -> listOf(Part("Cadence", true) { r, p0, _ -> r.at(M.CAD, p0) })
        Attr.HOLD -> listOf(
            Part("Duty factor drift", false) { r, _, _ -> r.dfDrift() },
            Part("Ground time drift", false) { r, _, _ -> r.gctDrift() },
            Part("Stiffness drift", true) { r, _, _ -> r.lssDriftPct() },
        )
        Attr.BOUNCE -> listOf(Part("Vertical oscillation", false) { r, p0, _ -> r.at(M.VO, p0) })
        Attr.SPRING -> listOf(Part("Leg spring stiffness", true) { r, p0, _ -> r.at(M.LSS, p0) })
        Attr.EFFICIENCY -> listOf(Part("Running effectiveness", true) { r, p0, kg -> r.re(p0, kg) })
    }

    /** Where [v] ranks among [all] (0 = worst, 1 = best): share of values worse, ties counting half. */
    fun percentile(v: Double, all: List<Double>, higherBetter: Boolean): Double {
        if (all.isEmpty()) return 0.5
        var worse = 0.0
        for (x in all) {
            if (abs(x - v) < 1e-12) worse += 0.5
            else if ((x < v) == higherBetter) worse += 1.0
        }
        return worse / all.size
    }

    /** Outdoor runs from [from] (inclusive) to [to] (exclusive). */
    fun between(runs: List<Run>, from: LocalDate, to: LocalDate, treadmill: Boolean = false): List<Run> =
        runs.filter { r -> r.treadmill == treadmill && r.day?.let { !it.isBefore(from) && it.isBefore(to) } == true }

    /**
     * An attribute's score (0–1) as of [asOf]: each run in the 14 days before it is ranked against every run of the 90 days before it
     * (per part, then the parts averaged); the score is the average rank. Null when fewer than 6 runs in the 90 days have the metric,
     * or no run in the 14 days does.
     */
    fun score(a: Attr, runs: List<Run>, p0: Double, kg: Double?, asOf: LocalDate, treadmill: Boolean = false): Double? {
        val base = between(runs, asOf.minusDays(BASE_DAYS), asOf, treadmill)
        val win = between(runs, asOf.minusDays(WINDOW_DAYS), asOf, treadmill)
        val ps = parts(a)
        val pools = ps.map { p -> base.mapNotNull { p.value(it, p0, kg) } }
        if (pools.none { it.size >= MIN_RUNS }) return null
        val per = win.mapNotNull { r ->
            val ranks = ps.indices.mapNotNull { k ->
                if (pools[k].size < MIN_RUNS) null else ps[k].value(r, p0, kg)?.let { percentile(it, pools[k], ps[k].higherBetter) }
            }
            if (ranks.isEmpty()) null else ranks.average()
        }
        return if (per.isEmpty()) null else per.average()
    }

    /** How many runs in the 14 days before [asOf] have any Stryd data. */
    fun windowRuns(runs: List<Run>, asOf: LocalDate): Int = between(runs, asOf.minusDays(WINDOW_DAYS), asOf).count { it.hasStryd }

    /** Scores update weekly, on Mondays: the latest Monday on or before [today]. */
    fun updateDay(today: LocalDate): LocalDate = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    fun daysToUpdate(today: LocalDate): Int = (7 - ChronoUnit.DAYS.between(updateDay(today), today)).toInt()

    /** Latest, previous (a week earlier) and the 8-week range of weekly scores, all 0–1. */
    class Trend(val latest: Double?, val previous: Double?, val lo: Double?, val hi: Double?, val weekly: List<Pair<LocalDate, Double?>>)

    fun trend(a: Attr, runs: List<Run>, p0: Double, kg: Double?, today: LocalDate): Trend {
        val u = updateDay(today)
        val weekly = (7 downTo 0).map { k -> u.minusWeeks(k.toLong()).let { d -> d to score(a, runs, p0, kg, d) } }
        val vals = weekly.mapNotNull { it.second }
        return Trend(weekly.last().second, weekly[weekly.size - 2].second, vals.minOrNull(), vals.maxOrNull(), weekly)
    }

    /** Protect and Perform: the average of the attribute scores that feed each (null when none has a score). */
    fun gauge(scores: Map<Attr, Double?>): Pair<Double?, Double?> {
        val prot = scores.filter { it.key.protect && it.value != null }.values.map { it!! }
        val perf = scores.filter { it.key.perform && it.value != null }.values.map { it!! }
        return (if (prot.isEmpty()) null else prot.average()) to (if (perf.isEmpty()) null else perf.average())
    }

    fun pct(v: Double?): String = v?.let { "${(it * 100).roundToInt()}%" } ?: "–"

    // ======================================================================== series

    /** Per-run values of [f] (outdoor) as (date, run, value), oldest first. */
    fun series(runs: List<Run>, f: (Run) -> Double?): List<Triple<LocalDate, Run, Double>> =
        runs.filter { !it.treadmill }.mapNotNull { r -> val d = r.day ?: return@mapNotNull null; f(r)?.let { Triple(d, r, it) } }.sortedBy { it.first }

    /** Weekly (Monday) averages of [f] over the last [weeks] weeks up to [today]; null for weeks without a value. */
    fun weeklyMeans(runs: List<Run>, today: LocalDate, weeks: Int, f: (Run) -> Double?): List<Pair<LocalDate, Double?>> {
        val mon = updateDay(today)
        return (weeks - 1 downTo 0).map { k ->
            val s = mon.minusWeeks(k.toLong())
            val v = between(runs, s, s.plusDays(7)).mapNotNull(f)
            s to (if (v.isEmpty()) null else v.average())
        }
    }

    /** Average of [f] over runs in [from, to). */
    fun meanOf(runs: List<Run>, from: LocalDate, to: LocalDate, f: (Run) -> Double?): Double? =
        between(runs, from, to).mapNotNull(f).takeIf { it.isNotEmpty() }?.average()

    // ======================================================================== set 1

    /** What slips first late in long runs: the average early→late change per metric over [runs]. */
    class Slips(val gctMs: Double?, val lssPct: Double?, val cad: Double?, val fpr: Double?, val df: Double?, val n: Int)

    fun slips(runs: List<Run>): Slips {
        val l = runs.filter { it.early != null && it.late != null }
        fun avg(f: (Run) -> Double?) = l.mapNotNull(f).takeIf { it.isNotEmpty() }?.average()
        return Slips(avg { it.gctDrift() }, avg { it.lssDriftPct() }, avg { it.cadDrift() }, avg { it.fprDrift() }, avg { it.dfDrift() }, l.size)
    }

    /** A gentle flag: a title and the numbers behind it. */
    class Flag(val title: String, val lines: List<String>)

    /**
     * Early warning: the last 14 days against the 6 weeks before. Impact up 5%+ with stiffness down 3%+ together; duty factor drift up
     * 1.5 points or more on its own.
     */
    fun warnings(runs: List<Run>, p0: Double, today: LocalDate): List<Flag> {
        val out = ArrayList<Flag>()
        val now0 = today.minusDays(WINDOW_DAYS); val then0 = now0.minusDays(42)
        val ilrN = meanOf(runs, now0, today.plusDays(1)) { it.at(M.ILR, p0) }; val ilrT = meanOf(runs, then0, now0) { it.at(M.ILR, p0) }
        val lssN = meanOf(runs, now0, today.plusDays(1)) { it.at(M.LSS, p0) }; val lssT = meanOf(runs, then0, now0) { it.at(M.LSS, p0) }
        if (ilrN != null && ilrT != null && lssN != null && lssT != null && ilrT > 0 && lssT > 0 && ilrN >= ilrT * 1.05 && lssN <= lssT * 0.97)
            out += Flag("Impact up, stiffness down · 2 weeks", listOf(
                "Impact loading rate  ${fmt0(ilrT)} → ${fmt0(ilrN)} BW/s",
                "Leg spring stiffness  ${fmt1(lssT)} → ${fmt1(lssN)} kN/m"))
        val dfN = meanOf(runs, now0, today.plusDays(1)) { it.dfDrift() }; val dfT = meanOf(runs, then0, now0) { it.dfDrift() }
        if (dfN != null && dfT != null && dfN - dfT >= 1.5)
            out += Flag("Late-run duty factor drifting more · 2 weeks", listOf("Drift ${signed1(dfT)} → ${signed1(dfN)} points (first vs last 20%)"))
        return out
    }

    /** Per shoe: runs, the first 5 runs' and the last 5 runs' ground time and impact at [p0]. */
    class Shoe(val id: String, val name: String, val runs: Int, val km: Double?, val gctFirst: Double?, val gctLast: Double?, val ilrFirst: Double?, val ilrLast: Double?,
               val gct: List<Pair<LocalDate, Double>>)

    /** [names] / [km]: intervals.icu's gear list (id → name, km) for activities that carry only the gear id. A shoe is never named "null". */
    fun shoes(runs: List<Run>, p0: Double, names: Map<String, String> = emptyMap(), km: Map<String, Double> = emptyMap()): List<Shoe> =
        runs.filter { !it.treadmill && it.gearId != null }.groupBy { it.gearId!! }.map { (id, l) ->
        val s = l.sortedBy { it.date }
        fun avg(rs: List<Run>, m: M) = rs.mapNotNull { it.at(m, p0) }.takeIf { it.isNotEmpty() }?.average()
        Shoe(id, MechNext.shoeName(id, s.lastOrNull { MechNext.cleanName(it.gearName) != null }?.gearName, names), s.size, s.last().gearKm ?: km[id], avg(s.take(5), M.GCT), avg(s.takeLast(5), M.GCT), avg(s.take(5), M.ILR), avg(s.takeLast(5), M.ILR),
            s.mapNotNull { r -> val d = r.day ?: return@mapNotNull null; r.at(M.GCT, p0)?.let { d to it } })
    }.filter { it.runs >= 3 }.sortedByDescending { it.runs }

    /** Cadence and step length at one power level. */
    class Level(val watts: Double, val cad: Double, val stepM: Double, val secs: Double)

    /** Your runs' flat time grouped into power levels [width] W wide: cadence and step length (speed ÷ steps a second) in each. */
    fun levels(runs: List<Run>, width: Int = 40, minSecs: Double = 300.0): List<Level> {
        val g = HashMap<Int, Agg>()
        for (r in runs) if (!r.treadmill) for ((k, a) in r.bins) { val lv = (binMid(k) / width).toInt(); g[lv] = (g[lv] ?: Agg()).plus(a) }
        return g.keys.sorted().mapNotNull { lv ->
            val a = g[lv]!!
            val cad = a.mean(M.CAD, minSecs) ?: return@mapNotNull null; val spd = a.mean(M.SPD, minSecs) ?: return@mapNotNull null
            Level(lv * width + width / 2.0, cad, spd / (cad / 60.0), a.secsOf(M.CAD))
        }
    }

    /** "You speed up mostly by striding longer." from the lowest to the highest power level. */
    fun strideText(l: List<Level>): List<String> {
        if (l.size < 2) return emptyList()
        val a = l.first(); val b = l.last()
        val dc = b.cad - a.cad; val ds = b.stepM - a.stepM
        val pc = dc / a.cad; val psl = ds / a.stepM
        return listOf(
            "${a.watts.roundToInt()} → ${b.watts.roundToInt()} W: cadence ${signed0(dc)} spm, step ${signed2(ds)} m.",
            if (psl > pc) "You speed up mostly by striding longer." else "You speed up mostly with quicker steps.",
        )
    }

    // ======================================================================== set 2

    /** Weeks with 2+ strength sessions against stiffness the week after. */
    class GymLink(val weeks: List<Pair<LocalDate, Double?>>, val gymWeeks: Set<LocalDate>, val afterGym: Double?, val afterNone: Double?)

    fun gymLink(runs: List<Run>, gymDays: List<LocalDate>, p0: Double, today: LocalDate, weeks: Int = 10): GymLink {
        val w = weeklyMeans(runs, today, weeks) { it.at(M.LSS, p0) }
        val gw = w.map { it.first }.filter { s -> gymDays.count { !it.isBefore(s) && it.isBefore(s.plusDays(7)) } >= 2 }.toSet()
        val a = ArrayList<Double>(); val b = ArrayList<Double>()
        for (i in 0 until w.size - 1) {
            val x = w[i].second ?: continue; val y = w[i + 1].second ?: continue
            if (w[i].first in gw) a += y - x else b += y - x
        }
        return GymLink(w, gw, a.takeIf { it.isNotEmpty() }?.average(), b.takeIf { it.isNotEmpty() }?.average())
    }

    /** Race readiness shows only in the 4 days before an A or B race: that race's (date, name), else null. */
    fun readinessRace(races: List<Triple<String, String, String>>, today: LocalDate): Pair<LocalDate, String>? =
        races.mapNotNull { (date, name, cat) ->
            if (cat != "RACE_A" && cat != "RACE_B") return@mapNotNull null
            val d = runCatching { LocalDate.parse(date.take(10)) }.getOrNull() ?: return@mapNotNull null
            val k = ChronoUnit.DAYS.between(today, d)
            if (k in 0..4) d to name else null
        }.minByOrNull { it.first }

    // ======================================================================== form power

    /** Watts lost to form at [p0]: (your recent form power ratio − your best-quarter ratio of the 90 days) × p0. */
    fun wattsLost(recentFpr: Double?, allFpr: List<Double>, p0: Double): Pair<Double, Double>? {
        if (recentFpr == null || allFpr.size < MIN_RUNS) return null
        val s = allFpr.sorted()
        val best = s[((s.size - 1) * 0.25).roundToInt()]
        return best to ((recentFpr - best) / 100 * p0).coerceAtLeast(0.0)
    }

    /** Stiffness × form quadrant: which side of your own medians a run falls. */
    enum class Quad(val label: String, val text: String) {
        STIFF_LOW("Springy and smooth", "High stiffness, low form power: your best mix."),
        STIFF_HIGH("Springy but busy", "High stiffness, but more power goes into form."),
        SOFT_LOW("Soft but smooth", "Low stiffness, low form power."),
        SOFT_HIGH("Soft and busy", "Low stiffness, more power into form: often tired legs."),
    }

    fun quad(lss: Double, fpr: Double, medLss: Double, medFpr: Double): Quad = when {
        lss >= medLss && fpr <= medFpr -> Quad.STIFF_LOW
        lss >= medLss -> Quad.STIFF_HIGH
        fpr <= medFpr -> Quad.SOFT_LOW
        else -> Quad.SOFT_HIGH
    }

    /** Runs with strides: marked workout steps of 30 s or less (from the plan or the intervals), never guessed from power. */
    fun isStrides(r: Run): Boolean = r.strides >= 1

    /** Runs with hill sprints: steps of about 45–90 s named or labelled "hill". */
    fun isHillSprints(r: Run): Boolean = r.hills >= 1

    /** The [n] runs with the lowest form power ratio at [p0]. */
    fun bestForm(runs: List<Run>, p0: Double, n: Int = 5): List<Pair<Run, Double>> =
        runs.filter { !it.treadmill }.mapNotNull { r -> r.fpr(p0)?.let { r to it } }.sortedBy { it.second }.take(n)

    // ======================================================================== sets 3 and 4

    /** Ground time, impact and stiffness per slope class (any power). */
    fun hills(runs: List<Run>): Map<Int, Agg> {
        val g = HashMap<Int, Agg>()
        for (r in runs) if (!r.treadmill) for ((k, a) in r.slopes) g[k] = (g[k] ?: Agg()).plus(a)
        return g
    }

    /** A metric goal: [metric] key (see [goalValue]), the value at the start, the target, by a date. */
    class Goal(val metric: String, val start: Double, val target: Double, val startDate: LocalDate, val by: LocalDate)

    val GOAL_METRICS = listOf("fpr" to "Form power ratio (%)", "lss" to "Leg spring stiffness (kN/m)", "gct" to "Ground time (ms)",
        "vo" to "Vertical oscillation (cm)", "ilr" to "Impact loading rate (BW/s)", "cad" to "Cadence (spm)", "dfd" to "Duty factor drift (points)")

    fun goalValue(metric: String, r: Run, p0: Double): Double? = when (metric) {
        "fpr" -> r.fpr(p0); "lss" -> r.at(M.LSS, p0); "gct" -> r.at(M.GCT, p0); "vo" -> r.at(M.VO, p0)
        "ilr" -> r.at(M.ILR, p0); "cad" -> r.at(M.CAD, p0); "dfd" -> r.dfDrift(); else -> null
    }

    /** How far along: 0 at the start value, 1 at the target (either direction), clamped. */
    fun goalProgress(g: Goal, now: Double): Double {
        val span = g.target - g.start
        if (abs(span) < 1e-9) return 1.0
        return ((now - g.start) / span).coerceIn(0.0, 1.0)
    }

    /** Least-squares slope per week of (day, value) points; null under 3 points. */
    fun slopePerWeek(pts: List<Pair<LocalDate, Double>>): Double? {
        if (pts.size < 3) return null
        val x = pts.map { it.first.toEpochDay().toDouble() / 7.0 }; val y = pts.map { it.second }
        val mx = x.average(); val my = y.average()
        val den = x.sumOf { (it - mx) * (it - mx) }
        if (den <= 0) return null
        return x.indices.sumOf { (x[it] - mx) * (y[it] - my) } / den
    }

    /** Whether the trend gets there in time: the change a week needed from [now] at [today]. */
    fun neededPerWeek(g: Goal, now: Double, today: LocalDate): Double? {
        val weeks = ChronoUnit.DAYS.between(today, g.by) / 7.0
        if (weeks <= 0) return null
        return (g.target - now) / weeks
    }

    fun onPace(slope: Double?, needed: Double?): Boolean? {
        if (slope == null || needed == null) return null
        if (abs(needed) < 1e-9) return true
        return slope / needed >= 1.0
    }

    /** One row of a two-run (or treadmill vs outdoor) comparison. */
    class Row(val label: String, val a: String, val b: String, val better: Int /* 1 = b better, -1 = a better, 0 = same / unknown */)

    private fun better(a: Double?, b: Double?, higherBetter: Boolean, eps: Double): Int {
        if (a == null || b == null || abs(a - b) < eps) return 0
        return if ((b > a) == higherBetter) 1 else -1
    }

    /** Compares two runs at [p0]. */
    fun compare(a: Run, b: Run, p0: Double, kg: Double?): List<Row> {
        val rows = ArrayList<Row>()
        fun add(label: String, f: (Run) -> Double?, fmt: (Double) -> String, hb: Boolean, eps: Double) {
            val x = f(a); val y = f(b)
            if (x == null && y == null) return
            rows += Row(label, x?.let(fmt) ?: "–", y?.let(fmt) ?: "–", better(x, y, hb, eps))
        }
        add("Stiffness", { it.at(M.LSS, p0) }, { fmt1(it) }, true, 0.05)
        add("Form power ratio", { it.fpr(p0) }, { "${fmt1(it)}%" }, false, 0.05)
        add("Air power", { it.air(p0) }, { "${fmt1(it)}%" }, false, 0.05)
        add("Ground time", { it.at(M.GCT, p0) }, { "${fmt0(it)} ms" }, false, 0.5)
        add("Vertical osc.", { it.at(M.VO, p0) }, { "${fmt1(it)} cm" }, false, 0.05)
        add("Impact", { it.at(M.ILR, p0) }, { fmt0(it) }, false, 0.5)
        add("Cadence", { it.at(M.CAD, p0) }, { fmt0(it) }, true, 0.5)
        add("Effectiveness", { it.re(p0, kg) }, { String.format(java.util.Locale.US, "%.3f", it) }, true, 0.002)
        add("DF drift", { it.dfDrift() }, { signed1(it) }, false, 0.1)
        add("Slip point", { it.slipMin?.toDouble() }, { "${it.roundToInt()} min" }, true, 0.5)
        add("Efficiency factor (icu)", { it.ef }, { String.format(java.util.Locale.US, "%.2f", it) }, true, 0.005)
        add("Temperature", { it.tempC }, { MechNext.fC(it) }, true, 1e9)
        add("Humidity", { it.humidity }, { "${fmt0(it)}%" }, true, 1e9)
        return rows
    }

    /** Treadmill against outdoor at [p0]: the average of each metric over each kind's runs. */
    fun treadVsOut(runs: List<Run>, p0: Double): List<Row>? {
        val o = runs.filter { !it.treadmill }; val t = runs.filter { it.treadmill }
        if (t.size < 2 || o.size < 2) return null
        fun avg(l: List<Run>, f: (Run) -> Double?) = l.mapNotNull(f).takeIf { it.isNotEmpty() }?.average()
        val rows = ArrayList<Row>()
        fun add(label: String, f: (Run) -> Double?, fmt: (Double) -> String) {
            val a = avg(o, f); val b = avg(t, f); if (a == null && b == null) return
            rows += Row(label, a?.let(fmt) ?: "–", b?.let(fmt) ?: "–", 0)
        }
        add("Cadence", { it.at(M.CAD, p0) }, { fmt0(it) })
        add("Ground time", { it.at(M.GCT, p0) }, { "${fmt0(it)} ms" })
        add("Vertical osc.", { it.at(M.VO, p0) }, { "${fmt1(it)} cm" })
        add("Form power ratio", { it.fpr(p0) }, { "${fmt1(it)}%" })
        add("Stiffness", { it.at(M.LSS, p0) }, { fmt1(it) })
        add("Impact", { it.at(M.ILR, p0) }, { fmt0(it) })
        return rows.takeIf { it.isNotEmpty() }
    }

    /** The monthly report's lines for the month before [today]'s month: (label, text). */
    fun monthly(runs: List<Run>, p0: Double, kg: Double?, today: LocalDate): List<Pair<String, String>>? {
        val m0 = today.withDayOfMonth(1).minusMonths(1); val m1 = today.withDayOfMonth(1)
        if (between(runs, m0, m1).none { it.hasStryd }) return null
        val sEnd = Attr.entries.associateWith { score(it, runs, p0, kg, m1) }
        val sStart = Attr.entries.associateWith { score(it, runs, p0, kg, m0) }
        val (pr, pf) = gauge(sEnd)
        val out = ArrayList<Pair<String, String>>()
        out += "Protect / Perform" to "${pct(pr)} / ${pct(pf)}"
        val ch = Attr.entries.mapNotNull { a -> val e = sEnd[a]; val s = sStart[a]; if (e != null && s != null) a to (e - s) else null }
        ch.maxByOrNull { it.second }?.takeIf { it.second > 0.005 }?.let { out += "Biggest gain" to "${it.first.label} ${signed0(it.second * 100)}" }
        ch.minByOrNull { it.second }?.takeIf { it.second < -0.005 }?.let { out += "Biggest drop" to "${it.first.label} ${signed0(it.second * 100)}" }
        val w = warnings(between(runs, m0.minusDays(70), m1), p0, m1.minusDays(1))
        out += "Warnings" to (if (w.isEmpty()) "none this month" else w.joinToString("; ") { it.title })
        val sl = slips(between(runs, m0, m1).filter { it.isLong })
        sl.df?.let { out += "Duty factor drift (long runs)" to "${signed1(it)} points" }
        out += "Runs with Stryd data" to "${between(runs, m0, m1).count { it.hasStryd }}"
        return out
    }

    // ======================================================================== text

    fun fmt0(v: Double) = v.roundToInt().toString()
    fun fmt1(v: Double) = String.format(java.util.Locale.US, "%.1f", v)
    fun signed0(v: Double): String { val r = v.roundToInt(); return if (r > 0) "+$r" else if (r < 0) "−${-r}" else "0" }
    fun signed1(v: Double): String = (if (v < -0.05) "−" else if (v > 0.05) "+" else "") + String.format(java.util.Locale.US, "%.1f", abs(v))
    fun signed2(v: Double): String = (if (v < 0) "−" else "+") + String.format(java.util.Locale.US, "%.2f", abs(v))

    /** "6.2 mi (10 km)". */
    fun miKm(km: Double): String = "${(km / 1.609344).roundToInt()} mi (${km.roundToInt()} km)"
}
