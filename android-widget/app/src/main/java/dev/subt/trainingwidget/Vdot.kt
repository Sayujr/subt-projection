package dev.subt.trainingwidget

import kotlin.math.exp
import kotlin.math.sqrt

/** Daniels' running formula: VDOT from a race, race times and training paces from a VDOT. Pure. Metres, seconds. */
object Vdot {
    fun of(metres: Double, sec: Double): Double {
        val v = metres / sec * 60; val t = sec / 60
        return (-4.6 + 0.182258 * v + 0.000104 * v * v) / (0.8 + 0.1894393 * exp(-0.012778 * t) + 0.2989558 * exp(-0.1932605 * t))
    }
    /** Race time at [metres]. */
    fun time(vdot: Double, metres: Double): Double {
        var lo = metres / 8; var hi = metres / 1.5
        repeat(60) { val m = (lo + hi) / 2; if (of(metres, m) > vdot) lo = m else hi = m }
        return lo
    }
    /** Seconds per km at a share of VDOT. */
    fun pace(vdot: Double, share: Double): Double {
        val o = vdot * share; val v = (-0.182258 + sqrt(0.182258 * 0.182258 + 4 * 0.000104 * (o + 4.6))) / (2 * 0.000104)
        return 60000 / v
    }
    class Zone(val name: String, val what: String, val fast: Double, val slow: Double?)
    fun zones(v: Double) = listOf(Zone("Easy", "Recovery and most miles", pace(v, 0.70), pace(v, 0.62)), Zone("Marathon", "Steady, marathon effort", time(v, 42195.0) / 42.195, null),
        Zone("Threshold", "About one-hour race effort", pace(v, 0.88), null), Zone("Interval", "3 to 5 min hard reps", pace(v, 0.975), null), Zone("Repetition", "Short fast reps", pace(v, 1.05), null))
}

/** Your races, time trials and CP tests, found by name or intervals.icu's race mark, and what each is worth. Pure. */
object Tests {
    val TEST = Regex("""\bTT\b|time trial|\bCPT\b|\bCP test\b""", RegexOption.IGNORE_CASE)
    private val CPT = Regex("""\bCPT\b|\bCP test\b""", RegexOption.IGNORE_CASE)
    fun isTest(name: String) = TEST.containsMatchIn(name)
    private val HALF = Regex("""\bhalf\b|\bmarathon\b""", RegexOption.IGNORE_CASE)
    /** A run around a race or test, not the race itself. */
    private val AROUND = Regex("""warm-?\s?up|cool-?\s?down|^\s*w/u""", RegexOption.IGNORE_CASE)
    /** A race by intervals.icu's mark, a test by its name, or a half or marathon by name run at its distance. */
    fun counts(a: RunStore.Act) = a.isRun && !AROUND.containsMatchIn(a.name) && (a.race || isTest(a.name) || (HALF.containsMatchIn(a.name) && RaceDistance.of(a.metres * 0.97).let { it == RaceDistance.HALF || it == RaceDistance.FULL }))

    /** "5K time trial", "CP test", "Half". A race keeps its own name when it isn't a usual distance. */
    fun title(name: String, race: Boolean = true, metres: Double? = null): String {
        if (CPT.containsMatchIn(name)) return "CP test"
        val d = Regex("""(\d+(?:\.\d+)?)\s?-?(k|km|mi|mile|miles|m)\b""", RegexOption.IGNORE_CASE).find(name)?.let { m -> when (m.groupValues[2].lowercase()) { "k", "km" -> "${m.groupValues[1]}K"; "m" -> "${m.groupValues[1]} m"; else -> "${m.groupValues[1]} mile" } }
        if (isTest(name)) return (d ?: RaceDistance.of(null, name).takeIf { it != RaceDistance.OTHER }?.label)?.let { "$it time trial" } ?: "Time trial"
        val r = RaceDistance.of(null, name).takeIf { it != RaceDistance.OTHER } ?: if (race) RaceDistance.of(metres?.times(0.985)) else RaceDistance.OTHER
        return if (r != RaceDistance.OTHER) r.label else name.ifBlank { "Race" }.take(40)
    }

    /** The best part of a run: laps in a row worth the highest VDOT. At least 5 min and a mile; null when nothing is. */
    class Best(val metres: Double, val sec: Int, val watts: Double?) { val vdot get() = Vdot.of(metres, sec.toDouble()) }
    /** With a race's own distance in [metres], the laps that make it up come first. */
    fun best(l: List<SubtTarget.Lap>, metres: Double? = null): Best? {
        if (metres != null) best(l, metres * 0.985, metres * 1.04)?.let { return it }
        return best(l, 1560.0, Double.MAX_VALUE)
    }
    private fun best(l: List<SubtTarget.Lap>, from: Double, to: Double): Best? {
        var b: Best? = null
        for (i in l.indices) { var m = 0.0; var s = 0; var w = 0.0; var ws = 0
            for (k in i until l.size) { m += l[k].speed * l[k].sec; s += l[k].sec; l[k].watts?.let { w += it * l[k].sec; ws += l[k].sec }
                if (s >= 300 && m in from..to) { val x = Best(m, s, if (ws * 10 >= s * 9) w / ws else null); if (b == null || x.vdot > b!!.vdot) b = x } } }
        return b
    }
    /** The hardest lap, for a test too short to set a number. */
    fun hardest(l: List<SubtTarget.Lap>): SubtTarget.Lap? = l.filter { it.sec >= 60 && it.watts != null }.maxByOrNull { it.watts!! }

    class Result(val act: RunStore.Act, val title: String, val best: Best?, val top: SubtTarget.Lap?) {
        val date get() = act.date
        val vdot get() = best?.vdot
        /** intervals.icu's own eFTP from this run, when the run had a hard effort of 5 min or more for it to come from. */
        val cp: Double? get() = act.eftp?.takeIf { best != null && (act.eftpSec ?: 0) >= 300 }
        /** "20:53 · 360 W", or "3 min · 421 W". */
        val text: String get() = listOfNotNull(
            best?.let { SubtModel.time(it.sec.toDouble()) } ?: top?.let { if (it.sec >= 175) "${Math.round(it.sec / 60.0)} min" else Fmt.durSec(it.sec) },
            (best?.watts ?: top?.watts)?.let { "${Math.round(it)} W" }).joinToString(" · ")
    }
    fun results(acts: Collection<RunStore.Act>, laps: Map<String, RunStore.Laps>, from: String, to: String): List<Result> =
        acts.filter { counts(it) && it.date in from..to }.sortedByDescending { it.start.ifEmpty { it.date } }.map { a ->
            val l = laps[a.id]?.laps.orEmpty()
            // a part well under the hardest lap is the easy running around a short test, not the test
            Result(a, title(a.name, a.race, a.metres), best(l, RaceDistance.entries.firstOrNull { title(a.name).startsWith(it.label) }?.metres)?.takeIf { b -> val t = hardest(l); t == null || b.watts == null || t.sec >= 300 || b.watts >= t.watts!! * 0.88 }, hardest(l)) }

    /** Your own pace at some watts, from a straight line through your laps; null outside the watts you have run. */
    class Line(val a: Double, val b: Double, val lo: Double, val hi: Double) { fun speed(w: Double): Double? = (a + b * w).takeIf { w >= lo * 0.93 && w <= hi * 1.05 && it > 0.8 } }
    fun line(l: List<ExpDist.Lap>): Line? {
        val x = l.filter { it.sec >= 45 && it.watts != null && it.watts!! > 100 && it.speed > 1.4 }
        if (x.size < 12) return null
        val s = x.sumOf { it.sec.toDouble() }; val mw = x.sumOf { it.sec * it.watts!! } / s; val mv = x.sumOf { it.sec * it.speed } / s
        val den = x.sumOf { it.sec * (it.watts!! - mw) * (it.watts!! - mw) }; if (den <= 0) return null
        val b = x.sumOf { it.sec * (it.watts!! - mw) * (it.speed - mv) } / den
        return if (b <= 0) null else Line(mv - b * mw, b, x.minOf { it.watts!! }, x.maxOf { it.watts!! })
    }
}
