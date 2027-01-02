package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * How far a planned run is likely to go, when its event in intervals.icu has no distance: every planned step's own target (resolved to
 * watts or bpm by intervals.icu) → the speed you usually run at that target (median of your laps near it over the last [DAYS] days) × the
 * step's time. Nothing is shown when a step has too little running near its target. Pure: no Android calls.
 */
object ExpDist {
    const val DAYS = 42L

    /** One planned step, repeats already written out. [rest]: a standing rest (no target, "rest" in its text), which covers no ground. */
    data class Target(val sec: Int, val metres: Double, val wLo: Double?, val wHi: Double?, val hrLo: Double?, val hrHi: Double?, val rest: Boolean = false) {
        val watts get() = if (wLo != null && wHi != null) (wLo + wHi) / 2 else null
        val bpm get() = if (hrLo != null && hrHi != null) (hrLo + hrHi) / 2 else null
    }

    /** One lap of a past run. */
    data class Lap(val sec: Int, val speed: Double, val watts: Double?, val hr: Double?)

    /** One line of the sheet: [count] steps of [sec] seconds at the same target. [speed] m/s. */
    data class Row(val count: Int, val sec: Int, val target: Target, val speed: Double, val metres: Double)
    data class Result(val metres: Double, val seconds: Int, val rows: List<Row>, val steps: List<Pair<Target, Double>>)

    private fun JSONObject.num(k: String): Double? = if (has(k) && !isNull(k)) optDouble(k).takeUnless { it.isNaN() } else null
    private val REST = Regex("\\b(rest|stand|standing)\\b", RegexOption.IGNORE_CASE)

    private fun band(st: JSONObject, resolved: String, raw: String, unit: Regex): Pair<Double, Double>? {
        val r = st.optJSONObject(resolved) ?: st.optJSONObject(raw)?.takeIf { unit.containsMatchIn(it.optString("units")) } ?: return null
        val lo = r.num("start") ?: r.num("value") ?: return null; val hi = r.num("end") ?: r.num("value") ?: lo
        return (minOf(lo, hi) to maxOf(lo, hi)).takeIf { it.second > 0 }
    }

    /** The planned steps of an event's workout_doc, with the targets intervals.icu resolved (`resolve=true`) or wrote in watts / bpm. */
    fun targets(doc: JSONObject?): List<Target> {
        val out = ArrayList<Target>()
        fun walk(a: JSONArray?) {
            for (i in 0 until (a?.length() ?: 0)) {
                val st = a!!.optJSONObject(i) ?: continue
                val inner = st.optJSONArray("steps")
                if (inner != null && inner.length() > 0) { repeat(st.optInt("reps", 1).coerceIn(1, 200)) { walk(inner) }; continue }
                val p = band(st, "_power", "power", Regex("^w(atts?)?$", RegexOption.IGNORE_CASE)); val h = band(st, "_hr", "hr", Regex("bpm", RegexOption.IGNORE_CASE))
                out += Target(st.optInt("duration", 0), st.num("distance") ?: 0.0, p?.first, p?.second, h?.first, h?.second,
                    rest = p == null && h == null && REST.containsMatchIn(st.optString("text")))
            }
        }
        walk(doc?.optJSONArray("steps"))
        return out
    }

    /** Short text form kept with the saved calendar: "600,0,236,256,,;60,0,,,,,r". */
    fun encode(t: List<Target>): String? = t.takeIf { it.isNotEmpty() }?.joinToString(";") { s ->
        fun n(v: Double?) = v?.let { String.format(Locale.US, "%.1f", it).removeSuffix(".0") } ?: ""
        listOf("${s.sec}", n(s.metres), n(s.wLo), n(s.wHi), n(s.hrLo), n(s.hrHi)).joinToString(",") + (if (s.rest) ",r" else "")
    }
    fun decode(s: String?): List<Target> = if (s.isNullOrBlank()) emptyList() else runCatching {
        s.split(";").map { p -> val x = p.split(","); Target(x[0].toInt(), x[1].toDoubleOrNull() ?: 0.0, x[2].toDoubleOrNull(), x[3].toDoubleOrNull(), x[4].toDoubleOrNull(), x[5].toDoubleOrNull(), x.getOrNull(6) == "r") }
    }.getOrDefault(emptyList())

    /** The speed half of the time in [l] was run under. */
    private fun median(l: List<Lap>): Double {
        val s = l.sortedBy { it.speed }; val half = s.sumOf { it.sec } / 2.0; var c = 0.0
        for (x in s) { c += x.sec; if (c >= half) return x.speed }
        return s.last().speed
    }

    /** m/s you usually run at this target; null when there are too few laps near it. */
    fun speedAt(t: Target, laps: List<Lap>): Double? {
        val w = t.watts; val h = t.bpm
        if (w != null) {
            val l = laps.filter { it.sec >= 45 && it.watts != null }
            for (d in intArrayOf(10, 20, 35)) l.filter { abs(it.watts!! - w) <= d }.let { if (it.size >= 5) return median(it) }
        } else if (h != null) {
            val l = laps.filter { it.sec >= 600 && it.hr != null }
            for (d in intArrayOf(4, 7, 12)) l.filter { abs(it.hr!! - h) <= d }.let { if (it.size >= 3) return median(it) }
        }
        return null
    }

    fun of(targets: List<Target>, laps: List<Lap>): Result? {
        if (targets.none { !it.rest }) return null
        val known = HashMap<Target, Double?>()
        val steps = ArrayList<Pair<Target, Double>>()
        for (t in targets) {
            if (t.rest) { steps += t to 0.0; continue }
            if (t.sec <= 0 && t.metres <= 0) return null
            val v = known.getOrPut(t.copy(sec = 0, metres = 0.0)) { speedAt(t, laps) } ?: return null
            steps += t to v
        }
        fun metres(t: Target, v: Double) = if (t.metres > 0) t.metres else v * t.sec
        fun secs(t: Target, v: Double) = if (t.sec > 0) t.sec else if (v > 0) (t.metres / v).roundToInt() else 0
        val rows = steps.filter { !it.first.rest }.groupBy { it.first }.map { (t, l) -> Row(l.size, secs(t, l[0].second), t, l[0].second, l.size * metres(t, l[0].second)) }
        return Result(steps.sumOf { metres(it.first, it.second) }, steps.sumOf { secs(it.first, it.second) }, rows, steps)
    }

    // ---- words
    /** "~6.4 mi" */
    fun mi(metres: Double): String = "~" + String.format(Locale.US, "%.1f", metres / 1609.344) + " mi"
    /** "~6.4 mi (10.3 km)" */
    fun both(metres: Double): String = mi(metres) + String.format(Locale.US, " (%.1f km)", metres / 1000)
    /** "53 mi (85 km)", whole numbers. */
    fun whole(metres: Double): String = "${(metres / 1609.344).roundToInt()} mi (${(metres / 1000).roundToInt()} km)"
    /** "To run ~53 mi (85 km), estimated" */
    fun total(metres: Double): String = String.format(Locale.US, "To run ~%d mi (%d km), estimated", (metres / 1609.344).roundToInt(), (metres / 1000).roundToInt())
    fun targetText(t: Target): String = when {
        t.wLo != null -> band(t.wLo, t.wHi!!) + " W"
        t.hrLo != null -> band(t.hrLo, t.hrHi!!) + " bpm"
        else -> ""
    }
    private fun band(a: Double, b: Double) = if (a.roundToInt() == b.roundToInt()) "${a.roundToInt()}" else "${a.roundToInt()}–${b.roundToInt()}"
    fun rowText(r: Row): String = (if (r.count > 1) "${r.count} × " else "") + Fmt.durSec(r.sec) + " at " + targetText(r.target)
    /** "you usually run 7:16/mi · 8.3 mph" */
    fun speedText(v: Double): String { val s = (1609.344 / v).roundToInt(); return "you usually run ${s / 60}:${String.format(Locale.US, "%02d", s % 60)}/mi · " + String.format(Locale.US, "%.1f mph", v * 2.236936) }

    /**
     * Where the halfway point of the session falls among the planned steps: "Just after rep 3", "During rep 4", "In the warm-up". [hard]: is
     * this step one of the reps. null when the run has no reps.
     */
    fun turnText(r: Result, hard: (Target) -> Boolean = { isHard(it, r.steps.map { s -> s.first }) }): String? {
        if (r.steps.none { hard(it.first) }) return null
        val half = r.metres / 2; var at = 0.0; var rep = 0
        val reps = r.steps.count { hard(it.first) }
        for ((t, v) in r.steps) {
            val m = if (t.metres > 0) t.metres else v * t.sec
            val h = hard(t); if (h) rep++
            if (at + m >= half) return when {
                h && half - at < m * 0.15 && rep > 1 -> "Just before rep $rep of $reps"
                h && at + m - half < m * 0.15 -> "Just after rep $rep of $reps"
                h -> "During rep $rep of $reps"
                rep == 0 -> "In the warm-up"
                rep >= reps -> "In the cool-down"
                else -> "Just after rep $rep of $reps"
            }
            at += m
        }
        return null
    }
    /** A rep: its target is in the top part of the session's range, and the session has both hard and easy steps. */
    fun isHard(t: Target, all: List<Target>): Boolean {
        val w = t.watts ?: return false; val ws = all.mapNotNull { it.watts }
        val hi = ws.max(); val lo = ws.min()
        return hi >= lo * 1.2 && w >= lo + (hi - lo) * 0.7
    }
}
