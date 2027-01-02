package dev.subt.trainingwidget

import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * Shoe mileage, the pure part. A pair's total is always intervals.icu's own (its gear list); the app never adds up a total itself. How many
 * miles a pair had at an earlier run is that total minus the runs in it since then, for the graph only.
 */
object Shoes {
    /** How far back runs are listed. */
    const val DAYS = 150L
    /** Runs with the metric a pair needs before a change is read from it (first 5 against last 5, as on the Mechanics page). */
    const val MIN_RUNS = 6
    const val ENDS = 5
    /** The first listed run was within this many miles of new: "since new". */
    const val NEW_MI = 30.0
    val LIMITS = listOf(300, 400, 450)
    const val M_PER_MI = 1609.344

    /** One item of intervals.icu's gear list. */
    data class Gear(val id: String, val name: String?, val meters: Double?, val retired: Boolean)
    /** One run and the pair it was run in. */
    data class RunShoe(val id: String, val date: LocalDate, val name: String, val gearId: String, val meters: Double, val treadmill: Boolean)

    /** A pair. [listed]: it's in intervals.icu's gear list (else it has no name and no total there yet). [runs] in date order. */
    class Pair(val id: String, val name: String, val meters: Double?, val listed: Boolean, val retired: Boolean, val runs: List<RunShoe>) {
        val last: LocalDate? get() = runs.lastOrNull()?.date
        val miles: Double? get() = meters?.div(M_PER_MI)

        /** Miles on the pair after each run (by run id), or null when intervals.icu has no total or the total is less than these runs. */
        fun odometer(): Map<String, Double>? {
            var m = meters ?: return null
            val out = HashMap<String, Double>()
            for (r in runs.asReversed()) { out[r.id] = m / M_PER_MI; m -= r.meters }
            return out.takeIf { m >= -500 }
        }
    }

    enum class Metric(val label: String, val m: MechMath.M, val unit: String, val decimals: Int) {
        GROUND("Ground time", MechMath.M.GCT, "ms", 0), IMPACT("Impact", MechMath.M.ILR, "BW/s", 0), SPRING("Leg spring", MechMath.M.LSS, "kN/m", 1);

        /** From this change on it counts as one (ground time in ms, the others in %). */
        val step: Double get() = if (this == GROUND) 4.0 else 5.0
    }

    /** One dot of a pair's graph. [mi]: miles on the pair then (null: not known). */
    class Pt(val run: RunShoe, val mi: Double?, val v: Double)

    /** [worse]: the pair may be wearing (longer ground time, more impact, less spring). */
    class Change(val text: String, val kind: Kind) { enum class Kind { FEW, SAME, WORSE, BETTER } }

    fun pairs(gear: List<Gear>, runs: List<RunShoe>): List<Pair> {
        val by = runs.sortedWith(compareBy({ it.date }, { it.id })).groupBy { it.gearId }
        val listed = gear.map { g -> Pair(g.id, MechNext.cleanName(g.name) ?: unnamed(g.id), g.meters?.takeIf { it > 0 }, true, g.retired, by[g.id].orEmpty()) }
        val ids = gear.map { it.id }.toSet()
        val missing = by.filterKeys { it !in ids }.map { (id, l) -> Pair(id, unnamed(id), null, false, false, l) }
        return (listed + missing).sortedWith(compareByDescending<Pair> { it.last }.thenByDescending { it.meters ?: 0.0 })
    }

    /** "Unnamed shoe …1234": the end of its id tells two of them apart. */
    fun unnamed(id: String) = "Unnamed shoe …${id.takeLast(4)}"

    fun inUse(p: List<Pair>) = p.filter { !it.retired && it.runs.isNotEmpty() }
    fun idle(p: List<Pair>) = p.filter { !it.retired && it.runs.isEmpty() }
    fun retired(p: List<Pair>) = p.filter { it.retired }

    /** The pair's outdoor runs that have [metric] at [p0] watts, from the Mechanics page's saved runs. */
    fun points(p: Pair, metric: Metric, mech: Map<String, MechMath.Run>, p0: Double?): List<Pt> {
        if (p0 == null) return emptyList()
        val odo = p.odometer()
        return p.runs.filter { !it.treadmill }.mapNotNull { r ->
            val v = mech[r.id]?.takeIf { !it.treadmill }?.at(metric.m, p0) ?: return@mapNotNull null
            Pt(r, odo?.get(r.id), v)
        }
    }

    /** The first 5 runs against the last 5: "+6 ms since new", "no change", "too few runs yet". */
    fun change(p: Pair, pts: List<Pt>, metric: Metric): Change {
        if (pts.size < MIN_RUNS) return Change("too few runs yet", Change.Kind.FEW)
        val a = pts.take(ENDS).map { it.v }.average(); val b = pts.takeLast(ENDS).map { it.v }.average()
        val d = if (metric == Metric.GROUND) b - a else if (a > 0) (b / a - 1) * 100 else 0.0
        if (kotlin.math.abs(d) < metric.step) return Change("no change", Change.Kind.SAME)
        val worse = if (metric == Metric.SPRING) d < 0 else d > 0
        return Change("${MechMath.signed0(d)}${if (metric == Metric.GROUND) " ms" else "%"} ${since(p, pts.first())}", if (worse) Change.Kind.WORSE else Change.Kind.BETTER)
    }

    private fun since(p: Pair, first: Pt): String {
        val start = first.mi?.minus(first.run.meters / M_PER_MI) ?: return "since ${day(first.run.date)}"
        return if (start <= NEW_MI) "since new" else "since ${Fmt.whole(start.roundToInt())}"
    }

    private fun day(d: LocalDate) = d.format(java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.US))

    /** "19 runs · last Tue"; "19 runs · last 4 Oct" over a week ago. */
    fun runsLine(p: Pair, today: LocalDate): String {
        val l = p.last ?: return "No runs in the last 5 months"
        val ago = java.time.temporal.ChronoUnit.DAYS.between(l, today)
        val on = when { ago <= 0L -> "today"; ago < 7L -> l.format(java.time.format.DateTimeFormatter.ofPattern("EEE", java.util.Locale.US)); else -> day(l) }
        return "${p.runs.size} run${if (p.runs.size == 1) "" else "s"} in 5 months · last $on"
    }

    fun miKm(meters: Double) = MechMath.miKm(meters / 1000)

    /** Pairs past your own number that you haven't been told about at that number. [limits] in miles, [told]: the number each was told at. */
    fun toTell(p: List<Pair>, limits: Map<String, Int>, told: Map<String, Int>): List<Pair> = p.filter { s ->
        val at = limits[s.id] ?: return@filter false
        !s.retired && past(s, at) && told[s.id] != at
    }

    fun past(p: Pair, limit: Int?): Boolean = limit != null && (p.miles ?: 0.0) >= limit
}
