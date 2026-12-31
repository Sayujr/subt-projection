package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.roundToInt

/**
 * "Get back by a date": tries every mix of the tools you allow and keeps the ones that reach the target by a Sunday without going over
 * your limits. Pure; it only suggests. Each tool's changes come from [Planner.changes], so the rules are the same (one double a week,
 * nothing on a trip); here rides and walks also stay off race and test days and the day before. A tool's effect on Fitness is simply
 * added to the others', so each is worked out once and thousands of mixes take a moment.
 */
object PlannerSolve {
    enum class Goal(val label: String) { LEVEL("Level with no dip"), BEFORE("Back to before the dip"), NUMBER("A Fitness number") }

    /** What was asked: [number] only counts for [Goal.NUMBER]. [sunday] and [midweek]: library workouts for the two rotations. */
    data class Ask(val goal: Goal, val by: LocalDate, val tools: Set<Planner.Tool>, val number: Double = 0.0,
                   val sunday: List<String> = emptyList(), val midweek: List<String> = emptyList(), val limits: Planner.Limits = Planner.Limits())

    /** A mix that gets there. [minutes] a week extra; [ctl] Fitness on the day. [weeksOver]: weeks over the limit, all of them over in the plan as it is too. */
    class Way(val title: String, val scenario: Planner.Scenario, val minutes: Int, val ctl: Double, val lowestForm: Double, val weeksOver: Int)

    /** [now]: Fitness on the day with the plan as it is. [ways] empty with [already] false: not possible by then; [earliest] is the first Sunday that is. */
    class Answer(val target: Double, val now: Double, val already: Boolean, val ways: List<Way>, val earliest: LocalDate?)

    val RUN_TOOLS = setOf(Planner.Tool.SUNDAY, Planner.Tool.MIDWEEK, Planner.Tool.EASY_LONG, Planner.Tool.DOUBLE)

    private class Opt(val set: (Planner.Scenario) -> Planner.Scenario, val run: Boolean, val fit: DoubleArray, val fat: DoubleArray, val share: Double, val minutes: Int)
    private class Mix(val opts: List<Opt>, val minutes: Int, val ctl: Double, val low: Double, val over: Int)

    /** The settings tried for each tool. */
    private fun settings(t: Planner.Tool, a: Ask): List<(Planner.Scenario) -> Planner.Scenario> = when (t) {
        Planner.Tool.SUNDAY -> if (a.sunday.isEmpty()) emptyList() else listOf { s -> s.copy(on = s.on + t, sunday = a.sunday) }
        Planner.Tool.MIDWEEK -> if (a.midweek.isEmpty()) emptyList() else listOf { s -> s.copy(on = s.on + t, midweek = a.midweek) }
        Planner.Tool.EASY_LONG -> listOf(75, 90).flatMap { m -> listOf(1, 2).map { e -> { s: Planner.Scenario -> s.copy(on = s.on + t, easyTo = m, easyEvery = e) } } }
        Planner.Tool.DOUBLE -> listOf(30, 40).map { m -> { s: Planner.Scenario -> s.copy(on = s.on + t, doubleMin = m) } }
        Planner.Tool.BIKE -> listOf(20, 30, 40, 60).map { m -> { s: Planner.Scenario -> s.copy(on = s.on + t, bikeMin = m) } }
        Planner.Tool.BIKE_WEEKEND -> listOf(10, 20, 30).map { m -> { s: Planner.Scenario -> s.copy(on = s.on + t, bikeWeekendMin = m) } }
        Planner.Tool.WALKS -> listOf(20, 30).map { m -> { s: Planner.Scenario -> s.copy(on = s.on + t, walkMin = m) } }
        Planner.Tool.XFACTOR -> emptyList()   // it trades Fitness for speed: never a way back
    }

    fun target(d: Planner.Data, dip: Planner.Dip?, a: Ask, by: LocalDate): Double? = when (a.goal) {
        Goal.LEVEL -> dip?.line?.get(by)?.let { it - Planner.LEVEL_WITHIN }
        Goal.BEFORE -> dip?.let { Math.round(it.before * 10) / 10.0 - 0.05 }
        Goal.NUMBER -> a.number - 0.05
    }

    /** The first Sunday a tool can still do something for. */
    fun firstSunday(d: Planner.Data): LocalDate = Planner.window(d, Planner.Scenario("", "")).first.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))

    fun solve(d: Planner.Data, dip: Planner.Dip?, a: Ask): Answer? {
        val base = Planner.project(d) ?: return null
        val now = base.ctlOn(a.by) ?: return null
        val goal = target(d, dip, a, a.by) ?: return null
        if (now >= goal) return Answer(goal, now, true, emptyList(), null)
        val ways = ways(d, dip, a, a.by)
        var earliest: LocalDate? = null
        if (ways.isEmpty()) {
            var s = a.by.plusWeeks(1)
            while (earliest == null && !s.isAfter(d.last) && ChronoUnit.WEEKS.between(firstSunday(d), s) < 12) {
                if ((base.ctlOn(s) ?: 0.0) >= (target(d, dip, a, s) ?: Double.MAX_VALUE) || ways(d, dip, a, s).isNotEmpty()) earliest = s
                s = s.plusWeeks(1)
            }
        }
        return Answer(goal, now, false, ways, earliest)
    }

    private fun ways(d: Planner.Data, dip: Planner.Dip?, a: Ask, by: LocalDate): List<Way> {
        val goal = target(d, dip, a, by) ?: return emptyList()
        val first = firstSunday(d)
        if (by.isBefore(first)) return emptyList()
        val weeks = ChronoUnit.WEEKS.between(first, by).toInt() + 1
        val blank = Planner.Scenario("solve", "", weeks = weeks)
        val n = ChronoUnit.DAYS.between(d.today, by).toInt() + 1
        val start = d.byDate[d.today.minusDays(1)] ?: return emptyList()
        val fit0 = DoubleArray(n) { d.byDate[d.today.plusDays(it.toLong())]?.fit ?: 0.0 }
        val fat0 = DoubleArray(n) { d.byDate[d.today.plusDays(it.toLong())]?.fat ?: 0.0 }
        val before = d.byDate[d.today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY)).minusDays(7)]?.ctl
        val guard = Planner.guardDays(d)

        /** Fitness on the last day, the lowest Form, and which weeks go over the limits. */
        fun play(opts: List<Opt>): Triple<Double, Double, Set<Int>> {
            var c = start.ctl; var x = start.atl; var low = Double.MAX_VALUE; var weekLow = Double.MAX_VALUE; var prev = before; var w = 0
            val over = HashSet<Int>()
            for (i in 0 until n) {
                var f = fit0[i]; var g = fat0[i]
                for (o in opts) { f += o.fit[i]; g += o.fat[i] }
                val s = LoadModel.step(c, x, f.coerceAtLeast(0.0), g.coerceAtLeast(0.0)); c = s.first; x = s.second
                val form = FormCalc.of(c, x); low = minOf(low, form); weekLow = minOf(weekLow, form)
                if (d.today.plusDays(i.toLong()).dayOfWeek == DayOfWeek.SUNDAY) {
                    if (Planner.overRamp(prev?.let { c - it }, a.limits) || Planner.overForm(weekLow, a.limits)) over += w
                    prev = c; weekLow = Double.MAX_VALUE; w++
                }
            }
            return Triple(c, low, over)
        }
        val (planCtl, _, planOver) = play(emptyList())

        val perTool = a.tools.map { t ->
            settings(t, a).mapNotNull { set ->
                val ch = Planner.changes(d, set(blank)).filter { it.writes && !it.date.isAfter(by) && !(it is Planner.Change.Add && it.date in guard) }
                if (ch.isEmpty()) return@mapNotNull null
                val fit = DoubleArray(n); val fat = DoubleArray(n)
                for (c in ch) { val i = ChronoUnit.DAYS.between(d.today, c.date).toInt(); val f = LoadFactors.of(c.type, d.factors); fit[i] += c.loadDelta * f.ctl; fat[i] += c.loadDelta * f.atl }
                Opt(set, t in RUN_TOOLS, fit, fat, Planner.shares(d, ch, by).values.sum(), (ch.sumOf { it.minutesDelta }.toDouble() / weeks).roundToInt())
            }
        }.filter { it.isNotEmpty() }

        val found = ArrayList<Mix>()
        val pick = ArrayList<Opt>()
        fun go(i: Int, share: Double) {
            if (i == perTool.size) {
                if (pick.isEmpty() || planCtl + share < goal) return
                val (c, low, over) = play(pick)
                if (c >= goal && planOver.containsAll(over)) found += Mix(pick.toList(), pick.sumOf { it.minutes }, c, low, over.size)
                return
            }
            go(i + 1, share)
            for (o in perTool[i]) { pick += o; go(i + 1, share + o.share); pick.removeAt(pick.size - 1) }
        }
        go(0, 0.0)
        if (found.isEmpty()) return emptyList()
        val order = compareBy<Mix>({ it.minutes }, { it.opts.size }, { -it.low })
        val out = ArrayList<Pair<String, Mix>>()
        fun add(title: String, m: Mix?) { if (m != null && out.none { it.second === m }) out += title to m }
        add("Least extra time", found.minWithOrNull(order))
        add("No extra running", found.filter { m -> m.opts.none { it.run } }.minWithOrNull(order))
        add("Gentlest on Form", found.minWithOrNull(compareBy<Mix> { -it.low.roundToInt() }.then(order)))
        return out.map { (t, m) -> Way(t, m.opts.fold(blank) { s, o -> o.set(s) }, m.minutes, m.ctl, m.low, m.over) }
    }

    /** "Bike 40 min on weekdays + walks 20 min". */
    fun words(s: Planner.Scenario): String = Planner.Tool.values().filter { it in s.on }.joinToString(" + ") { t -> when (t) {
        Planner.Tool.SUNDAY -> "long run rotation"
        Planner.Tool.MIDWEEK -> "midweek long run"
        Planner.Tool.EASY_LONG -> "easy runs to ${s.easyTo} min" + if (s.easyEvery > 1) " every ${s.easyEvery} weeks" else ""
        Planner.Tool.DOUBLE -> "one ${s.doubleMin} min evening double a week"
        Planner.Tool.BIKE -> "bike ${s.bikeMin} min on weekdays"
        Planner.Tool.BIKE_WEEKEND -> "bike ${s.bikeWeekendMin} min at weekends"
        Planner.Tool.WALKS -> "three ${s.walkMin} min walks a week"
        Planner.Tool.XFACTOR -> "a faster session every ${s.xEvery} weeks"
    } }.replaceFirstChar { it.uppercase() }
}
