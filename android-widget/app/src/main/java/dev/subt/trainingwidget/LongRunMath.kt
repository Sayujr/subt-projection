package dev.subt.trainingwidget

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The maths behind the long-run report, the Durability / Engine / Fueling / Effort pages and the after-run carbs / RPE prompt.
 * Pure (no Android). Decoupling, RPE, session RPE, carbs, load, Form, CP and power curves are always intervals.icu's numbers, fetched
 * elsewhere; nothing here computes its own version of those. What is computed here comes from the run's own streams:
 * duty factor drift, power at the same heart rate early vs late, the early-vs-late table and the best 5-min power after work done.
 */
object LongRunMath {
    /** A long run for the report: a run of 90 min or more (SubT sessions are never long runs). */
    const val LONG_SEC = 5400
    /** The carbs prompt shows by itself after runs of 75 min or more, time trials and races (never after SubT or shorter runs). */
    const val CARBS_SEC = 4500
    /** "Usual" is the average of the last 8 long runs. */
    const val USUAL_N = 8
    /** Wattson's fuel reminder: every 25 min on runs planned for 90 min or more. */
    const val FUEL_EVERY_SEC = 25 * 60
    const val GPH_CAP = 90
    const val GPH_STEP = 10
    /** At least this many matched seconds in each window before a first-vs-last number is shown. */
    const val MIN_SAMPLES = 30

    fun isRunType(type: String) = type.contains("Run", ignoreCase = true)

    fun isLongRun(type: String, name: String, seconds: Int): Boolean =
        isRunType(type) && seconds >= LONG_SEC && !SubtWorkouts.isSubtWorkout(name)

    fun carbsPrompt(type: String, name: String, seconds: Int, race: Boolean): Boolean =
        isRunType(type) && !SubtWorkouts.isSubtWorkout(name) && (seconds >= CARBS_SEC || race || Streaks.isTtName(name))

    // ---------------------------------------------------------------- streams

    /**
     * Which of our streams an intervals.icu stream is ("gct", "formpower"; intervals.icu's own "formratio" = StrydFormPowerRatio and
     * "airpct" = StrydAirPowerPct), from its type and name; null for the rest. Garmin's GarminGCT counts as ground contact too (Stryd's wins, see [streamRank]).
     */
    fun streamKind(type: String, name: String?): String? {
        for (raw in listOf(type, name.orEmpty())) {
            val t = raw.lowercase(Locale.US).filter { it in 'a'..'z' }
            if (t.isEmpty() || t.contains("balance") || t.contains("chest") || t.contains("wattson")) continue
            if (t.contains("formpower") && (t.contains("ratio") || t.contains("pct") || t.contains("percent"))) return "formratio"
            if (t.contains("airpower")) return "airpct"
            if (t.contains("percent")) continue
            if (t == "gct" || t == "garmingct" || t.contains("groundcontact") || t.contains("groundtime") || t.contains("stancetime")) return "gct"
            if (t.contains("formpower")) return "formpower"
        }
        return null
    }

    /** Stryd's streams first (0), others (1), Garmin's native ones (snake_case like stance_time, or named Garmin…) last (2). */
    fun streamRank(type: String): Int {
        val t = type.lowercase(Locale.US)
        return when { t.contains("stryd") -> 0; t.contains("garmin") || t.contains('_') -> 2; else -> 1 }
    }

    /** Ground contact in ms: a stream in seconds (median under 3) is turned into ms. */
    fun gctToMs(v: List<Double?>): List<Double?> {
        val m = median(v.filterNotNull().filter { it > 0 }) ?: return v
        return if (m < 3) v.map { it?.times(1000) } else v
    }

    /** One run's 1-second streams. Cadence is steps per minute (intervals.icu's per-foot value × 2). Empty list = not recorded. */
    data class Streams(
        val watts: List<Double?>, val hr: List<Double?> = emptyList(), val spm: List<Double?> = emptyList(), val gctMs: List<Double?> = emptyList(),
        val formPower: List<Double?> = emptyList(), val vel: List<Double?> = emptyList(), val alt: List<Double?> = emptyList(), val dist: List<Double?> = emptyList(),
        /** intervals.icu's StrydFormPowerRatio (a ratio, 0.35, or %) and StrydAirPowerPct (%), as recorded. */
        val formRatio: List<Double?> = emptyList(), val airPct: List<Double?> = emptyList(),
    )

    fun median(v: List<Double>): Double? = if (v.isEmpty()) null else v.sorted().let { s -> if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2 }

    /** Duty factor in %: ground contact (s) × cadence (steps/min) ÷ 60. */
    fun dutyFactor(gctMs: Double, spm: Double): Double = gctMs / 1000.0 * spm / 60.0 * 100.0

    /** True where the ground is flat (grade within 2% over ±15 s). Without altitude, every second counts as flat. */
    fun flatMask(s: Streams, n: Int): BooleanArray {
        if (s.alt.size < n) return BooleanArray(n) { true }
        val dist: List<Double?> = when {
            s.dist.size >= n -> s.dist
            s.vel.size >= n -> { var acc = 0.0; s.vel.map { v -> acc += (v ?: 0.0); acc } }
            else -> return BooleanArray(n) { true }
        }
        return BooleanArray(n) { i ->
            val j0 = maxOf(0, i - 15); val j1 = minOf(n - 1, i + 15)
            val d0 = dist[j0]; val d1 = dist[j1]; val a0 = s.alt[j0]; val a1 = s.alt[j1]
            if (d0 == null || d1 == null || a0 == null || a1 == null) true
            else { val dd = d1 - d0; dd >= 20 && abs((a1 - a0) / dd) <= 0.02 }
        }
    }

    data class Cmp(val first: Double, val last: Double) {
        val diff get() = last - first
        val pct get() = if (first != 0.0) (last / first - 1) * 100 else 0.0
    }

    /** First 20% vs last 20% of the run: power at the same heart rate; the rest at matched power (±5%). Flat, moving seconds only. */
    data class EarlyLate(
        val hrRef: Double? = null, val powerAtHr: Cmp? = null, val duty: Cmp? = null, val gct: Cmp? = null,
        val cadence: Cmp? = null, val effectiveness: Cmp? = null, val formRatio: Cmp? = null,
        /** Air power, % of power (intervals.icu's StrydAirPowerPct). */
        val air: Cmp? = null,
    ) {
        /** Duty factor drift in percentage points (last minus first; lower is better). */
        val dutyDrift: Double? get() = duty?.diff
        /** Late power at the same HR, % against early (0 = held; negative = faded). */
        val latePowerPct: Double? get() = powerAtHr?.pct
    }

    fun earlyLate(s: Streams, kg: Double?): EarlyLate {
        val n = s.watts.size
        if (n < 600) return EarlyLate()
        val flat = flatMask(s, n)
        fun moving(i: Int): Boolean {
            val w = s.watts[i] ?: return false
            if (w <= 30) return false
            if (s.vel.size >= n && (s.vel[i] ?: 0.0) <= 1.0) return false
            if (s.spm.size >= n && (s.spm[i] ?: 0.0) < Cadence.WALK) return false
            return flat[i]
        }
        val cut = n / 5
        val first = (0 until cut).filter { moving(it) }
        val last = (n - cut until n).filter { moving(it) }
        if (first.size < MIN_SAMPLES || last.size < MIN_SAMPLES) return EarlyLate()

        // power at the same heart rate (±3 bpm of the early median)
        val hrRef = if (s.hr.size >= n) median(first.mapNotNull { s.hr[it] }) else null
        val pah = hrRef?.let { ref ->
            val f = first.filter { i -> s.hr[i]?.let { abs(it - ref) <= 3 } == true }.mapNotNull { s.watts[it] }
            val l = last.filter { i -> s.hr[i]?.let { abs(it - ref) <= 3 } == true }.mapNotNull { s.watts[it] }
            if (f.size >= MIN_SAMPLES && l.size >= MIN_SAMPLES) Cmp(f.average(), l.average()) else null
        }

        // matched power (±5% of the early median)
        val pRef = median(first.mapNotNull { s.watts[it] }) ?: return EarlyLate(hrRef, pah)
        val fp = first.filter { i -> s.watts[i]?.let { abs(it / pRef - 1) <= 0.05 } == true }
        val lp = last.filter { i -> s.watts[i]?.let { abs(it / pRef - 1) <= 0.05 } == true }
        fun cmp(f: (Int) -> Double?): Cmp? {
            val x = fp.mapNotNull(f); val y = lp.mapNotNull(f)
            return if (x.size >= MIN_SAMPLES && y.size >= MIN_SAMPLES) Cmp(x.average(), y.average()) else null
        }
        val hasG = s.gctMs.size >= n; val hasC = s.spm.size >= n; val hasF = s.formPower.size >= n; val hasV = s.vel.size >= n
        val gct = if (hasG) cmp { s.gctMs[it]?.takeIf { g -> g > 50 } } else null
        val cad = if (hasC) cmp { s.spm[it] } else null
        val duty = if (hasG && hasC) cmp { i -> val g = s.gctMs[i]; val c = s.spm[i]; if (g != null && g > 50 && c != null && c > 0) dutyFactor(g, c) else null } else null
        // form power ratio: intervals.icu's own stream when recorded (a ratio is turned into %), else form power ÷ power
        val rScale = if ((median(s.formRatio.filterNotNull().filter { it > 0 }) ?: 100.0) < 1.5) 100.0 else 1.0
        val form = if (s.formRatio.size >= n) cmp { i -> s.formRatio[i]?.takeIf { it > 0 }?.times(rScale) }
            else if (hasF) cmp { i -> val f = s.formPower[i]; val w = s.watts[i]; if (f != null && f > 0 && w != null && w > 0) f / w * 100 else null } else null
        val air = if (s.airPct.size >= n) cmp { i -> s.airPct[i]?.takeIf { it > 0 } } else null
        val eff = if (hasV && kg != null && kg > 25) cmp { i -> val v = s.vel[i]; val w = s.watts[i]; if (v != null && v > 0 && w != null && w > 0) v / (w / kg) else null } else null
        return EarlyLate(hrRef, pah, duty, gct, cad, eff, form, air)
    }

    /** How well a number held from first to last 20%, 0–1 (1 = no change, 0 = 10% or more change). For the bars in section C. */
    fun held(c: Cmp): Double = (1 - abs(c.pct) / 10.0).coerceIn(0.05, 1.0)

    // ---------------------------------------------------------------- durability

    /**
     * Best [win]-second average power whose window starts after [kjPerKg] kJ per kg of work (cumulative power ÷ weight).
     * Null when the run never reached that much work, or has no full window after it.
     */
    fun bestAfter(watts: List<Double?>, kg: Double, kjPerKg: Double, win: Int = 300): Double? {
        val n = watts.size
        if (n < win || kg <= 0) return null
        val need = kjPerKg * 1000.0 * kg
        val sum = DoubleArray(n + 1); val cnt = IntArray(n + 1)
        for (i in 0 until n) { val w = watts[i]; sum[i + 1] = sum[i] + (w ?: 0.0); cnt[i + 1] = cnt[i] + (if (w != null) 1 else 0) }
        var best: Double? = null
        for (i in 0..n - win) {
            if (sum[i] < need) continue
            val c = cnt[i + win] - cnt[i]
            if (c < win * 0.9) continue
            val avg = (sum[i + win] - sum[i]) / c
            if (best == null || avg > best) best = avg
        }
        return best
    }

    /** Best 5-min powers fresh / after 10 / after 20 kJ/kg over several runs (each the best of any run that got there). */
    data class Durab(val fresh: Double, val t10: Double?, val t20: Double?) {
        val drop10: Double? get() = t10?.let { (it / fresh - 1) * 100 }
        val drop20: Double? get() = t20?.let { (it / fresh - 1) * 100 }
    }

    fun durability(runs: List<Triple<Double?, Double?, Double?>>): Durab? {
        val f = runs.mapNotNull { it.first }.maxOrNull() ?: return null
        return Durab(f, runs.mapNotNull { it.second }.maxOrNull(), runs.mapNotNull { it.third }.maxOrNull())
    }

    /** Running costs about 1 kJ per kg per km: kJ/kg of work as miles. */
    fun kjMiles(kjPerKg: Int): Int = (kjPerKg / Fmt.KM_PER_MI).roundToInt()

    fun dropText(d: Durab): String {
        val parts = listOfNotNull(d.drop10?.let { "${sgn0(it)}% after 10" }, d.drop20?.let { "${sgn0(it)}% after 20 kJ/kg" })
        if (parts.isEmpty()) return "No long run reached 10 kJ/kg yet"
        val mi = listOfNotNull(d.drop10?.let { kjMiles(10) }, d.drop20?.let { kjMiles(20) }).joinToString(" / ")
        return "Drop: " + parts.joinToString(" · ") + (if (d.drop20 == null) " kJ/kg" else "") + " (≈$mi mi, ${listOfNotNull(d.drop10?.let { "10" }, d.drop20?.let { "20" }).joinToString(" / ")} km)"
    }

    // ---------------------------------------------------------------- fueling

    fun gph(carbsG: Double?, movingSec: Int): Double? = if (carbsG == null || carbsG < 0 || movingSec <= 0) null else carbsG / (movingSec / 3600.0)

    fun gramsFor(gph: Int, movingSec: Int): Int = (gph * movingSec / 3600.0).roundToInt()

    /** Gut training: +10 g/h after a long run whose stomach score was 3 or less; otherwise hold. Rounded to 5, capped at 90. */
    fun nextGph(lastGph: Double?, stomach: Int?): Int? {
        val g = lastGph ?: return null
        val base = ((g / 5).roundToInt() * 5).coerceAtMost(GPH_CAP)
        return if (stomach != null && stomach <= 3) (base + GPH_STEP).coerceAtMost(GPH_CAP) else base
    }

    data class Item(val label: String, val grams: Int)
    val ITEMS = listOf(Item("Gel", 25), Item("Drink", 30), Item("Chews", 40))
    /** g/h choices in the after-run prompt (90+ is saved as 90). */
    val GPH_CHOICES = listOf(50, 60, 75, 90)

    fun itemsGrams(counts: Map<String, Int>): Int = ITEMS.sumOf { (counts[it.label] ?: 0) * it.grams }

    fun stomachWord(s: Int): String = when { s <= 3 -> "fine"; s <= 6 -> "some trouble"; else -> "rough" }

    /** Wattson: say the fuel reminder once [elapsedSec] passes the next 25-min mark ([saidCount] said so far). */
    fun fuelDue(elapsedSec: Int, saidCount: Int, every: Int = FUEL_EVERY_SEC): Boolean = elapsedSec >= (saidCount + 1) * every

    /** Runs planned for 90 min or more get the fuel reminder. */
    fun fuelRun(plannedSec: Int): Boolean = plannedSec >= LONG_SEC

    // ---------------------------------------------------------------- effort

    data class Fit(val a: Double, val b: Double, val n: Int) { fun at(x: Double) = a + b * x }

    /** Least-squares line through (x, y): usual RPE against average power as % of CP. Needs 6+ runs and some spread of power. */
    fun fit(pts: List<Pair<Double, Double>>): Fit? {
        if (pts.size < 6) return null
        val mx = pts.sumOf { it.first } / pts.size; val my = pts.sumOf { it.second } / pts.size
        val sxx = pts.sumOf { (it.first - mx) * (it.first - mx) }
        if (sxx < 1e-6) return null
        val b = pts.sumOf { (it.first - mx) * (it.second - my) } / sxx
        return Fit(my - b * mx, b, pts.size)
    }

    /** Steady runs for the RPE model: not SubT, TT or race, 20 min or more, average power 55–92% of CP. */
    fun steady(name: String, seconds: Int, race: Boolean, pctCp: Double?): Boolean =
        !race && !Streaks.isTtName(name) && !SubtWorkouts.isSubtWorkout(name) && seconds >= 1200 && pctCp != null && pctCp in 0.55..0.92

    /** How many of the latest runs in a row felt harder than usual (residual 0.5 or more). */
    fun harderStreak(residuals: List<Double>, by: Double = 0.5): Int = residuals.reversed().takeWhile { it >= by }.size

    fun fatigueFlag(residuals: List<Double>): Boolean = harderStreak(residuals) >= 4

    /** Foster session RPE (RPE × minutes); intervals.icu's own session_rpe when it has one. */
    fun sessionRpe(icuSessionRpe: Double?, rpe: Int?, movingSec: Int): Double? =
        icuSessionRpe?.takeIf { it > 0 } ?: rpe?.takeIf { it > 0 }?.let { it * movingSec / 60.0 }

    // ---------------------------------------------------------------- report

    enum class Tone { GOOD, WARN, BAD, NONE }

    /** The usual: the average of the last [USUAL_N] values (oldest first in, newest last), or null. */
    fun usual(values: List<Double?>): Double? = values.filterNotNull().takeLast(USUAL_N).takeIf { it.isNotEmpty() }?.average()

    /** Green when as good as usual or better, amber when worse by under [tol], red when worse by [tol] or more. */
    fun tone(value: Double, usual: Double?, lowerBetter: Boolean, tol: Double): Tone {
        val u = usual ?: return Tone.NONE
        val worse = if (lowerBetter) value - u else u - value
        return when { worse <= 0 -> Tone.GOOD; worse < tol -> Tone.WARN; else -> Tone.BAD }
    }

    /** One long run's numbers. */
    data class RunVals(val decoupling: Double? = null, val dutyDrift: Double? = null, val latePower: Double? = null,
                       val gph: Double? = null, val stomach: Int? = null, val rpe: Int? = null)

    /** [key]: which page the row opens: "durability", "fueling", "effort". [better]: better than usual (null: no usual). */
    data class Row(val id: String, val label: String, val short: String, val value: String, val note: String, val tone: Tone, val better: Boolean?, val page: String, val missing: Boolean = false)

    fun reportRows(cur: RunVals, past: List<RunVals>, aimGph: Int?): List<Row> {
        val rows = ArrayList<Row>()
        cur.decoupling?.let { v ->
            val u = usual(past.map { it.decoupling })
            val note = u?.let { val d = v - it; (if (d <= 0) "↓ " else "↑ ") + String.format(Locale.US, "%.1f", abs(d)) + " vs avg" } ?: ""
            rows += Row("dec", "Decoupling (icu)", "Dec", String.format(Locale.US, "%.1f%%", v), note, tone(v, u, true, 2.0), u?.let { v < it }, "durability")
        }
        cur.dutyDrift?.let { v ->
            val u = usual(past.map { it.dutyDrift })
            val note = u?.let { val d = v - it; (if (d <= 0) "↓ " else "↑ ") + String.format(Locale.US, "%.1f", abs(d)) } ?: ""
            rows += Row("duty", "Duty drift", "Duty", "${sgn1(v)} pts", note, tone(v, u, true, 0.6), u?.let { v < it }, "durability")
        }
        cur.latePower?.let { v ->
            val u = usual(past.map { it.latePower })
            rows += Row("late", "Late power @ HR", "Late", "${sgn0(v)}%", u?.let { "usual ${sgn0(it)}%" } ?: "", tone(v, u, false, 3.0), u?.let { v > it }, "durability")
        }
        val g = cur.gph
        if (g != null) {
            val u = usual(past.map { it.gph })
            val t = if (aimGph != null) when { g >= aimGph - 0.5 -> Tone.GOOD; g >= aimGph - 10 -> Tone.WARN; else -> Tone.BAD } else tone(g, u, false, 10.0)
            rows += Row("carbs", "Carbs", "g/h", "${g.roundToInt()} g/h", aimGph?.let { "aim $it" } ?: u?.let { "usual ${it.roundToInt()}" } ?: "", t,
                if (aimGph != null) g >= aimGph - 0.5 else u?.let { g > it }, "fueling")
        } else rows += Row("carbs", "Carbs", "g/h", "–", "tap to add", Tone.NONE, null, "fueling", missing = true)
        val s = cur.stomach
        if (s != null) {
            val u = usual(past.map { it.stomach?.toDouble() })
            val t = when { s <= 3 -> Tone.GOOD; s <= 6 -> Tone.WARN; else -> Tone.BAD }
            rows += Row("stomach", "Stomach", "Gut", "$s / 10", stomachWord(s), t, u?.let { s < it }, "fueling")
        } else rows += Row("stomach", "Stomach", "Gut", "–", "tap to add", Tone.NONE, null, "fueling", missing = true)
        val r = cur.rpe
        if (r != null) {
            val u = usual(past.map { it.rpe?.toDouble() })
            rows += Row("rpe", "RPE (icu)", "RPE", "$r", u?.let { "usual ${fmtUsual(it)}" } ?: "", tone(r.toDouble(), u, true, 1.0), u?.let { r < it }, "effort")
        } else rows += Row("rpe", "RPE (icu)", "RPE", "–", "tap to add", Tone.NONE, null, "effort", missing = true)
        return rows
    }

    private fun fmtUsual(v: Double): String = if (abs(v - v.roundToInt()) < 0.05) v.roundToInt().toString() else String.format(Locale.US, "%.1f", v)

    /** "durable day" (more than half better than usual), "mixed day" (half) or "tough day"; null without anything to compare. */
    fun dayWord(rows: List<Row>): String? {
        val cmp = rows.filter { it.better != null }
        if (cmp.isEmpty()) return null
        val b = cmp.count { it.better == true }
        return when { b * 2 > cmp.size -> "durable day"; b * 2 == cmp.size -> "mixed day"; else -> "tough day" }
    }

    fun summary(rows: List<Row>): String {
        val w = dayWord(rows) ?: return "First long runs: the usual builds up over 8 runs"
        val cmp = rows.filter { it.better != null }
        return w.replaceFirstChar { it.uppercase() } + " · ${cmp.count { it.better == true }} of ${cmp.size} better than usual"
    }

    /** The notification's key numbers: "Decoupling 4.2% · duty +1.0 · late power −3%". */
    fun keyLine(cur: RunVals): String = listOfNotNull(
        cur.decoupling?.let { String.format(Locale.US, "Decoupling %.1f%%", it) },
        cur.dutyDrift?.let { "duty ${sgn1(it)}" },
        cur.latePower?.let { "late power ${sgn0(it)}%" },
    ).joinToString(" · ").replaceFirstChar { it.uppercase() }

    /** "Next long run" tips under the report card. */
    fun tips(rows: List<Row>, cur: RunVals, nextGph: Int?): List<String> {
        val t = ArrayList<String>()
        val g = cur.gph
        when {
            nextGph != null && g != null && nextGph > g.roundToInt() -> t += "Fuel $nextGph g/h (gut training +${nextGph - ((g / 5).roundToInt() * 5).coerceAtMost(GPH_CAP)})"
            nextGph != null && cur.stomach != null && cur.stomach > 3 -> t += "Fuel $nextGph g/h again (stomach ${cur.stomach}: hold before stepping up)"
            nextGph != null -> t += "Fuel $nextGph g/h"
            else -> t += "Log carbs to start gut training (target 60–90 g/h over 2 h)"
        }
        if (rows.firstOrNull { it.id == "rpe" }?.tone == Tone.BAD) t += "Felt harder than usual: keep it easy"
        if ((cur.decoupling ?: 0.0) > 5) t += "Decoupling over 5%: start easier or fuel earlier"
        if (rows.firstOrNull { it.id == "duty" }?.tone == Tone.BAD) t += "Form faded late: quick, light steps in the last 20%"
        t += "Tap a row for its full trend"
        return t
    }

    // ---------------------------------------------------------------- engine

    /** Power at [t] seconds on a power curve (nearest point within 10%), or null. */
    fun curveAt(secs: List<Int>, watts: List<Double>, t: Int): Double? {
        var bi = -1; var bd = Int.MAX_VALUE
        for (k in 0 until minOf(secs.size, watts.size)) { val d = abs(secs[k] - t); if (d < bd) { bd = d; bi = k } }
        return if (bi >= 0 && bd <= t / 10) watts[bi].takeIf { !it.isNaN() && it > 50 } else null
    }

    fun ratioNote(r: Double): String = when {
        r < 1.10 -> "aerobic-limited → a VO2 block helps"
        r <= 1.20 -> "balanced"
        else -> "big top end → CP work pays more"
    }

    // ---------------------------------------------------------------- text

    fun sgn0(v: Double): String { val r = v.roundToInt(); return if (r > 0) "+$r" else if (r < 0) "−${-r}" else "0" }
    fun sgn1(v: Double): String { val s = String.format(Locale.US, "%.1f", abs(v)); return if (s == "0.0") "0.0" else (if (v > 0) "+" else "−") + s }
}
