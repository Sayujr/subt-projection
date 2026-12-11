package dev.subt.trainingwidget

import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.time.temporal.IsoFields
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Pure logic behind the progressive-overload gym page (backlog 5 Dec): per-exercise verdict against the expected range from the progression
 * rules, volume (work sets only), counts, weekly / monthly aggregation and muscle-group sets per week against an aim. No Android here.
 * The set roles, targets and progression come from [GymRules]; nothing in those rules is changed.
 */
object GymOverload {
    /** An exercise is "overloaded" only when heavier or more reps than last time AND the top set's RPE is at or under this (or not logged). */
    const val RPE_CAP = 8.5
    const val MAIN_RPE_CAP = 9.5

    enum class Dot { GREEN, AMBER, GREY }

    class Counts(val warm: Int, val work: Int, val holds: Int)

    /** The sets of one exercise that make the weight line: work sets; for a compound its rep sets (a top double is left out of the line). */
    fun lineWork(sets: List<Gym.SetLog>, compound: Boolean): List<Gym.SetLog> {
        val cls = GymRules.classify(sets, compound)
        val work = cls.filter { it.role == GymRules.Role.WORK }
        val reps = if (compound) work.filter { !it.top } else work
        return (reps.ifEmpty { work }).map { it.set }
    }

    fun counts(sets: List<Gym.SetLog>, compound: Boolean): Counts {
        val r = GymRules.roles(sets, compound)
        return Counts(r.count { it == GymRules.Role.WARMUP }, r.count { it == GymRules.Role.WORK }, r.count { it == GymRules.Role.HOLD })
    }

    /** Sets x reps x weight over the work sets only (warm-ups and holds are not volume). */
    fun volume(sets: List<Gym.SetLog>, compound: Boolean): Double {
        val r = GymRules.roles(sets, compound)
        return sets.filterIndexed { i, _ -> r[i] == GymRules.Role.WORK }.sumOf { it.weightLb * it.reps }
    }

    class ExResult(
        val title: String, val compound: Boolean, val cls: List<GymRules.Classified>, val counts: Counts,
        val work: List<Gym.SetLog>, val top: Gym.SetLog?, val topRpe: Double?, val topReps: Int,
        val compared: Boolean, val lastTop: Double?, val rangeLo: Double?, val rangeHi: Double?,
        val dot: Dot, val overloaded: Boolean, val next: Double?, val text: String,
        /** Top work weight of each earlier session, oldest first (at most 6). */
        val trend: List<Double>,
    ) {
        /** Work-set volume of each earlier session of this exercise, oldest first (at most 6), and today's. */
        var volTrend: List<Double> = emptyList()
        var volume: Double = 0.0
        /** Hevy-style PR lines earned today against all earlier history ([prs]). */
        var prs: List<String> = emptyList()
        val setsLabel: String get() = if (work.isEmpty()) "holds only" else {
            val reps = work.groupingBy { it.reps }.eachCount().entries.maxWithOrNull(compareBy<Map.Entry<Int, Int>>({ it.value }, { it.key }))?.key ?: 0
            "${work.size}×$reps"
        }
    }

    /**
     * One exercise today against its earlier sessions ([history], oldest first). The expected range is last time's top weight up to the
     * target the progression rules give; [planned] replaces the top of the range for a compound (its planned weight).
     * Dot: amber = heavier than last time but the top set's RPE is over the cap; green = heavier, at or above the range, RPE within the cap or
     * not logged; grey = held, lighter, or inside the range. Being over target is never bad by itself.
     */
    fun assess(title: String, today: List<Gym.SetLog>, history: List<List<Gym.SetLog>>, planned: Double? = null): ExResult {
        val r = assessCore(title, today, history, planned)
        r.volume = volume(today, r.compound)
        r.volTrend = history.map { volume(it, r.compound) }.filter { it > 0 }.takeLast(6)
        r.prs = prs(today, history, r.compound)
        return r
    }

    /** Epley estimate, for 1..12 reps only (beyond that it is not meaningful). */
    fun epley(w: Double, reps: Int): Double? = if (reps in 1..12 && w > 0) w * (1 + reps / 30.0) else null

    /**
     * Hevy-style PRs of [today] against every earlier session in [history] (oldest first), over work sets only (warm-ups and iso holds
     * left out, as in [volume]). In this order: heaviest weight, best set at a weight used before (most reps there), set volume
     * (best weight x reps), session volume, est. 1RM (Epley, up to 12 reps). Empty when there is no earlier work.
     */
    fun prs(today: List<Gym.SetLog>, history: List<List<Gym.SetLog>>, compound: Boolean): List<String> {
        fun work(sets: List<Gym.SetLog>): List<Gym.SetLog> {
            val r = GymRules.roles(sets, compound)
            return sets.filterIndexed { i, x -> r[i] == GymRules.Role.WORK && x.weightLb > 0 && x.reps > 0 }
        }
        val tw = work(today)
        val prior = history.map { work(it) }.filter { it.isNotEmpty() }
        if (tw.isEmpty() || prior.isEmpty()) return emptyList()
        val pw = prior.flatten()
        val out = ArrayList<String>()
        if (tw.maxOf { it.weightLb } > pw.maxOf { it.weightLb } + 0.01) out += "PR: heaviest weight"
        val best = tw.filter { t -> pw.any { abs(it.weightLb - t.weightLb) < 0.25 } }
            .filter { t -> t.reps > pw.filter { abs(it.weightLb - t.weightLb) < 0.25 }.maxOf { it.reps } }
            .maxWithOrNull(compareBy<Gym.SetLog>({ it.weightLb }, { it.reps }))
        if (best != null) out += "PR: best set at ${Gym.n1(Math.rint(best.weightLb))} lb (${best.reps} reps)"
        if (tw.maxOf { it.weightLb * it.reps } > pw.maxOf { it.weightLb * it.reps } + 0.01) out += "PR: set volume"
        if (tw.sumOf { it.weightLb * it.reps } > prior.maxOf { s -> s.sumOf { it.weightLb * it.reps } } + 0.01) out += "PR: session volume"
        val te = tw.mapNotNull { epley(it.weightLb, it.reps) }.maxOrNull()
        val pe = pw.mapNotNull { epley(it.weightLb, it.reps) }.maxOrNull()
        if (te != null && (pe == null || te > pe + 0.01)) out += "PR: est. 1RM"
        return out
    }

    private fun assessCore(title: String, today: List<Gym.SetLog>, history: List<List<Gym.SetLog>>, planned: Double?): ExResult {
        val kind = GymRules.kindOf(title)
        val compound = kind == GymRules.ExKind.COMPOUND
        val cap = if (compound) MAIN_RPE_CAP else RPE_CAP
        val cls = GymRules.classify(today, compound)
        val cnt = counts(today, compound)
        val work = lineWork(today, compound)
        val prior = history.map { lineWork(it, compound) }.filter { it.isNotEmpty() }
        val trend = prior.takeLast(6).map { s -> s.maxOf { it.weightLb } }
        if (work.isEmpty()) return ExResult(title, compound, cls, cnt, work, null, null, 0, false, null, null, null, Dot.GREY, false, null,
            if (cnt.holds > 0) "◆ ${cnt.holds} hold${if (cnt.holds == 1) "" else "s"} · no range or bar for holds" else "no work sets", trend)
        val topW = work.maxOf { it.weightLb }
        val topSets = work.filter { it.weightLb >= topW - 0.75 }
        val topRpe = topSets.mapNotNull { GymRules.logged(it) }.maxOrNull()
        val topReps = topSets.sumOf { it.reps }
        if (prior.isEmpty()) return ExResult(title, compound, cls, cnt, work, topSets.last(), topRpe, topReps, false, null, null, null, Dot.GREY, false, null,
            "first time logged · ${Gym.n1(Math.rint(topW))} lb is the starting point", trend)
        val last = prior.last()
        val lastTop = last.maxOf { it.weightLb }
        val lastReps = last.filter { it.weightLb >= lastTop - 0.75 }.sumOf { it.reps }
        val step = Gym.learnIncrement((prior.flatten() + work).map { it.weightLb })
        var hi = if (compound) planned ?: (lastTop + Gym.stepLb(Gym.liftOfExercise(title)!!, lastTop)) else GymRules.targetFor(title, history)?.weight ?: lastTop
        hi = max(hi, lastTop)
        val rpeOver = topRpe != null && topRpe > cap + 0.01
        val heavier = topW > lastTop + 0.5
        val moreReps = !heavier && abs(topW - lastTop) <= 0.5 && topReps > lastReps
        val overloaded = (heavier || moreReps) && !rpeOver
        val dot = when {
            heavier && rpeOver -> Dot.AMBER
            heavier && topW >= hi - 0.5 -> Dot.GREEN
            else -> Dot.GREY
        }
        val lighter = topW < lastTop - 0.5
        // Never step down: a lighter top set does not become the new target, the previous best stays.
        val next = if (compound) null else GymRules.nextTarget(kind, work, step)?.next?.let { if (lighter) max(it, half(lastTop)) else it }
        val d = topW - lastTop
        fun aim() = next?.let { " · aim ${max(2, work.size)}×${GymRules.DOUBLE_TOP} @ ${Gym.n1(it)}" } ?: ""
        val text = when {
            dot == Dot.AMBER -> "↑ heavier but RPE ${Gym.n1(topRpe!!)} > ${Gym.n1(cap)} · keep ${Gym.n1(Math.rint(topW))}"
            heavier -> "↑ +${Gym.n1(Math.rint(d))} lb · overload ✓" + (if (dot == Dot.GREY) " · inside the range" else "") +
                (next?.let { if (it > topW + 0.1) " · next ${Gym.n1(it)}" else " · repeat ${Gym.n1(Math.rint(topW))}" } ?: "")
            moreReps -> "= same weight, +${topReps - lastReps} reps · overload ✓" + aim()
            lighter -> "↓ lighter than last time (${Gym.n1(Math.rint(lastTop))}) · target stays ${Gym.n1(Math.rint(lastTop))}"
            else -> "= held" + (if (cnt.holds > 0) " · ${cnt.holds} hold${if (cnt.holds == 1) "" else "s"}" else "") + aim()
        }
        return ExResult(title, compound, cls, cnt, work, topSets.last(), topRpe, topReps, true, lastTop, lastTop, hi, dot, overloaded, next, text, trend)
    }

    private fun half(v: Double) = Math.rint(v * 2) / 2

    private fun sameTitle(a: String, b: String) = a.equals(b, ignoreCase = true)

    /** Earlier logged sets of [title], oldest first, one list per workout. */
    fun historyOf(all: List<HevyWorkout>, title: String, before: HevyWorkout): List<List<Gym.SetLog>> =
        all.filter { it !== before && it.id != before.id && it.start != null && before.start != null && it.start.isBefore(before.start) }.sortedBy { it.start }
            .mapNotNull { w -> w.exercises.filter { sameTitle(it.title, title) }.takeIf { it.isNotEmpty() }?.flatMap { it.logs } }

    fun assessWorkout(w: HevyWorkout, all: List<HevyWorkout>, planned: (String) -> Double? = { null }): List<ExResult> =
        w.exercises.filter { it.sets.isNotEmpty() }.map { e -> assess(e.title, e.logs, historyOf(all, e.title, w), planned(e.title)) }

    /** "N of M exercises overloaded": M counts the exercises that could be compared with an earlier session. */
    fun overloadedCount(r: List<ExResult>): Pair<Int, Int> = r.count { it.overloaded } to r.count { it.compared }

    // ---------------------------------------------------------------- per session and trends

    class SessionStat(val date: LocalDate, val volume: Double, val work: Int, val warm: Int, val holds: Int)

    fun stat(w: HevyWorkout, zone: ZoneId = ZoneId.systemDefault()): SessionStat? {
        val d = w.date(zone) ?: return null
        var vol = 0.0; var work = 0; var warm = 0; var holds = 0
        for (e in w.exercises) {
            val compound = Gym.liftOfExercise(e.title) != null
            val c = counts(e.logs, compound)
            vol += volume(e.logs, compound); work += c.work; warm += c.warm; holds += c.holds
        }
        return SessionStat(d, vol, work, warm, holds)
    }

    fun stats(all: List<HevyWorkout>, zone: ZoneId = ZoneId.systemDefault()): List<SessionStat> =
        all.sortedBy { it.start }.mapNotNull { stat(it, zone) }

    enum class Metric(val label: String) { VOLUME("Volume"), WORK("Work sets"), HOLDS("Iso holds") }

    fun value(s: SessionStat, m: Metric): Double = when (m) { Metric.VOLUME -> s.volume; Metric.WORK -> s.work.toDouble(); Metric.HOLDS -> s.holds.toDouble() }

    // ---------------------------------------------------------------- Today chart range (8 sessions / 4 wk / 3 mo / 6 mo / 1 yr / All)

    enum class Range(val label: String, val sessions: Int, val days: Int) {
        S8("8 sessions", 8, 0), W4("4 wk", 0, 28), M3("3 mo", 0, 91), M6("6 mo", 0, 182), Y1("1 yr", 0, 365), ALL("All", 0, 0)
    }

    /** The first session index that can be the newest one shown: a chart needs two points. */
    fun minEnd(stats: List<SessionStat>): Int = min(1, max(0, stats.lastIndex))

    /** Indexes (in [stats], oldest first) of the sessions shown when the newest shown is index [end]: the last 8, or those within the range's days of it. */
    fun window(stats: List<SessionStat>, range: Range, end: Int): IntRange {
        if (stats.isEmpty()) return IntRange.EMPTY
        val e = end.coerceIn(minEnd(stats), stats.lastIndex)
        return when {
            range == Range.ALL -> 0..stats.lastIndex
            range.sessions > 0 -> max(0, e - range.sessions + 1)..e
            else -> {
                val cut = stats[e].date.minusDays(range.days.toLong())
                max(0, min(e - 1, stats.indexOfFirst { it.date.isAfter(cut) }.let { if (it < 0) e else it }))..e
            }
        }
    }

    /** "Nov 7" / "Dec 4". */
    fun dateLabel(d: LocalDate) = "${d.month.getDisplayName(TextStyle.SHORT, Locale.US)} ${d.dayOfMonth}"

    class Bucket(val label: String, val value: Double, val start: LocalDate)

    /** Bars with a rolling-average [trend] (null where there is no history yet, or the bar is still partial) and the dashed overall [average] of the full buckets. */
    class BarSeries(val buckets: List<Bucket>, val trend: List<Double?>, val average: Double?)

    const val ROLL_WEEKS = 4
    const val ROLL_MONTHS = 3

    private fun series(all: List<Bucket>, n: Int, window: Int, first: LocalDate?, partial: LocalDate, overall: List<Bucket>): BarSeries {
        fun ok(b: Bucket) = first != null && !b.start.isBefore(first) && b.start.isBefore(partial)
        val shown = all.takeLast(n)
        val off = all.size - shown.size
        val trend = shown.indices.map { i ->
            if (!ok(shown[i])) null else all.subList(max(0, off + i - window + 1), off + i + 1).filter { ok(it) }.map { it.value }.average()
        }
        val full = overall.filter { ok(it) }
        return BarSeries(shown, trend, if (full.isEmpty()) null else full.map { it.value }.average())
    }

    /** [weekly] [back] weeks earlier, with the 4-week rolling average and the average of every full week since the first session. */
    fun weeklySeries(stats: List<SessionStat>, today: LocalDate, metric: Metric, n: Int, back: Int = 0): BarSeries {
        val first = stats.minOfOrNull { it.date }?.let { Gym.weekStart(it) }
        val cur = Gym.weekStart(today)
        val weeks = if (first == null) 0 else (ChronoUnit.WEEKS.between(first, cur).toInt() + 1)
        return series(weekly(stats, today, metric, n + ROLL_WEEKS - 1, back), n, ROLL_WEEKS, first, cur, weekly(stats, today, metric, weeks, 0))
    }

    /** [monthly] [back] months earlier, with the 3-month rolling average and the average of every full month since the first session. */
    fun monthlySeries(stats: List<SessionStat>, today: LocalDate, metric: Metric, n: Int, back: Int = 0): BarSeries {
        val first = stats.minOfOrNull { it.date }?.withDayOfMonth(1)
        val cur = today.withDayOfMonth(1)
        val months = if (first == null) 0 else (ChronoUnit.MONTHS.between(first, cur).toInt() + 1)
        return series(monthly(stats, today, metric, n + ROLL_MONTHS - 1, back), n, ROLL_MONTHS, first, cur, monthly(stats, today, metric, months, 0))
    }

    /** How many buckets back the earliest session is, so paging can stop there. */
    fun weeksBack(stats: List<SessionStat>, today: LocalDate): Int = stats.minOfOrNull { it.date }?.let { ChronoUnit.WEEKS.between(Gym.weekStart(it), Gym.weekStart(today)).toInt() } ?: 0
    fun monthsBack(stats: List<SessionStat>, today: LocalDate): Int = stats.minOfOrNull { it.date }?.let { ChronoUnit.MONTHS.between(it.withDayOfMonth(1), today.withDayOfMonth(1)).toInt() } ?: 0

    /** The last [n] ISO weeks ending with the week of [today] (weeks without a session are 0). */
    fun weekly(stats: List<SessionStat>, today: LocalDate, metric: Metric, n: Int = 6, back: Int = 0): List<Bucket> {
        val cur = Gym.weekStart(today)
        return (back + n - 1 downTo back).map { k ->
            val ws = cur.minusWeeks(k.toLong())
            Bucket("W${ws.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)}", stats.filter { Gym.weekStart(it.date) == ws }.sumOf { value(it, metric) }, ws)
        }
    }

    /** The last [n] calendar months ending with the month of [today] (the current one is partial). */
    fun monthly(stats: List<SessionStat>, today: LocalDate, metric: Metric, n: Int = 6, back: Int = 0): List<Bucket> {
        val cur = today.withDayOfMonth(1)
        return (back + n - 1 downTo back).map { k ->
            val ms = cur.minusMonths(k.toLong())
            Bucket(ms.month.getDisplayName(TextStyle.SHORT, Locale.US) + (if (ms.monthValue == 1) " ’${ms.year % 100}" else ""), stats.filter { it.date.year == ms.year && it.date.month == ms.month }.sumOf { value(it, metric) }, ms)
        }
    }

    // ---------------------------------------------------------------- muscle groups

    enum class Group(val label: String, val aim: Int, val sample: String) {
        QUADS("Quads", 14, "leg extension"), HAMSTRINGS("Hamstrings", 12, "leg curl"), GLUTES("Glutes", 8, "glute drive"), CALVES("Calves", 8, "calf raise"),
        BACK("Back", 10, "seated row"), CHEST("Chest", 8, "chest press"), SHOULDERS("Shoulders", 6, "shoulder press"), CORE("Core", 6, "crunch"),
        BICEPS("Biceps", 8, "biceps curl"), TRICEPS("Triceps", 8, "triceps pushdown")
    }

    /** Hevy's primary_muscle_group values that are not one of the groups (forearms and the like): left out of the card, no table lookup. */
    private val HEVY_IGNORED = setOf("forearms", "cardio", "neck")

    private fun fromHevy(p: String): Group? = when (p) {
        "quadriceps", "adductors" -> Group.QUADS
        "hamstrings" -> Group.HAMSTRINGS
        "glutes", "abductors" -> Group.GLUTES
        "calves" -> Group.CALVES
        "lats", "upper_back", "lower_back", "traps" -> Group.BACK
        "chest" -> Group.CHEST
        "shoulders" -> Group.SHOULDERS
        "abdominals" -> Group.CORE
        "biceps" -> Group.BICEPS
        "triceps" -> Group.TRICEPS
        else -> null
    }

    /** Built-in table, first match wins (null = an exercise that is deliberately not counted, such as arms). */
    private val TABLE: List<Pair<List<String>, Group?>> = listOf(
        listOf("forearm", "wrist") to null,
        listOf("tricep", "pushdown", "push down", "skull", "close grip bench", "close-grip bench", "french press", "overhead extension", "kickback (dumbbell)") to Group.TRICEPS,
        listOf("bicep", "preacher", "hammer curl", "spider curl", "concentration curl") to Group.BICEPS,
        listOf("pallof", "crunch", "ab machine", "abdominal", "plank", "sit up", "sit-up", "situp", "leg raise", "core", "woodchop") to Group.CORE,
        listOf("leg extension", "leg press", "squat", "lunge", "adduct", "step up", "step-up", "sissy") to Group.QUADS,
        listOf("leg curl", "hamstring", "romanian", "stiff leg", "good morning", "nordic") to Group.HAMSTRINGS,
        listOf("curl") to Group.BICEPS,
        listOf("glute", "hip thrust", "abduct", "kickback", "bridge") to Group.GLUTES,
        listOf("calf", "calves") to Group.CALVES,
        listOf("reverse fly", "rear delt", "face pull", "lateral raise", "shoulder", "overhead press", "military press", "seated press", "arnold") to Group.SHOULDERS,
        listOf("chest", "bench", "push up", "push-up", "pec", "fly", "dip") to Group.CHEST,
        listOf("row", "pulldown", "pull down", "pull up", "pull-up", "pullup", "chin", "lat ", "deadlift", "back extension", "hyperextension", "shrug") to Group.BACK,
        listOf("press") to Group.SHOULDERS,
    )

    /** The muscle group of an exercise: Hevy's template primary muscle when it is known, else the built-in table. */
    fun groupOf(title: String, hevyPrimary: String? = null): Group? {
        val p = hevyPrimary?.trim()?.lowercase(Locale.US)?.replace(' ', '_')
        if (!p.isNullOrEmpty()) {
            if (p in HEVY_IGNORED) return null
            fromHevy(p)?.let { return it }
        }
        val t = title.lowercase(Locale.US) + " "
        return TABLE.firstOrNull { (keys, _) -> keys.any { t.contains(it) } }?.second
    }

    /** [sets] is every set counted (work + iso holds + warm-ups); [work], [holds] and [warm] are the parts of it. */
    class Tally(val sets: Map<Group, Int>, val titles: Map<Group, String>, val sessions: Int,
                val work: Map<Group, Int> = sets, val holds: Map<Group, Int> = emptyMap(), val warm: Map<Group, Int> = emptyMap())

    /** All sets per group over [from]..[to] (inclusive), split into work / hold / warm-up. [muscles]: Hevy template id to primary muscle group. */
    fun tally(all: List<HevyWorkout>, from: LocalDate, to: LocalDate, muscles: Map<String, String>, zone: ZoneId = ZoneId.systemDefault()): Tally {
        val sets = HashMap<Group, Int>(); val work = HashMap<Group, Int>(); val holds = HashMap<Group, Int>(); val warm = HashMap<Group, Int>()
        val titleCount = HashMap<Group, HashMap<String, Int>>()
        var sessions = 0
        for (w in all) {
            val d = w.date(zone) ?: continue
            if (d.isBefore(from) || d.isAfter(to)) continue
            sessions++
            for (e in w.exercises) {
                val g = groupOf(e.title, muscles[e.templateId]) ?: continue
                val c = counts(e.logs, Gym.liftOfExercise(e.title) != null)
                val total = c.work + c.holds + c.warm
                if (total <= 0) continue
                sets[g] = (sets[g] ?: 0) + total; work[g] = (work[g] ?: 0) + c.work; holds[g] = (holds[g] ?: 0) + c.holds; warm[g] = (warm[g] ?: 0) + c.warm
                val tc = titleCount.getOrPut(g) { HashMap() }
                tc[e.title] = (tc[e.title] ?: 0) + total
            }
        }
        return Tally(sets, titleCount.mapValues { (_, m) -> m.maxByOrNull { it.value }!!.key }, sessions, work, holds, warm)
    }

    class Period(val label: String, val from: LocalDate, val to: LocalDate) {
        val weeks: Double get() = (to.toEpochDay() - from.toEpochDay() + 1) / 7.0
    }

    /** The month the card covers: the current month once it is two weeks in, else the month before. */
    fun period(today: LocalDate, back: Int = 0): Period {
        val first = today.withDayOfMonth(1)
        val p = if (today.dayOfMonth < 14) {
            val pf = first.minusMonths(1)
            Period(pf.month.getDisplayName(TextStyle.FULL, Locale.US), pf, first.minusDays(1))
        } else Period(first.month.getDisplayName(TextStyle.FULL, Locale.US), first, today)
        if (back <= 0) return p
        val f = p.from.minusMonths(back.toLong())
        return Period(f.month.getDisplayName(TextStyle.FULL, Locale.US), f, f.plusMonths(1).minusDays(1))
    }

    /** How many months before [period]'s month the earliest workout is (the paging limit). */
    fun periodsBack(all: List<HevyWorkout>, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Int {
        val first = all.mapNotNull { it.date(zone) }.minOrNull() ?: return 0
        return ChronoUnit.MONTHS.between(first.withDayOfMonth(1), period(today).from).toInt().coerceAtLeast(0)
    }

    enum class Level { GOOD, LOW, RED }

    /** [perWeek] is every set (work + holds + warm-ups) per week; the three parts are for the stacked bar. */
    class MuscleRow(val group: Group, val perWeek: Double, val aim: Int, val workPerWeek: Double = perWeek, val holdPerWeek: Double = 0.0, val warmPerWeek: Double = 0.0) {
        val ratio: Double get() = if (aim <= 0) 1.0 else perWeek / aim
        /** Green from 75% of the aim, amber from 50%, red under half. */
        val level: Level get() = when { ratio >= 0.75 - 1e-9 -> Level.GOOD; ratio >= 0.5 - 1e-9 -> Level.LOW; else -> Level.RED }
        val shown: Int get() = Math.rint(perWeek).toInt()
    }

    fun muscleRows(t: Tally, p: Period, aims: Map<Group, Int>): List<MuscleRow> =
        Group.entries.map { g ->
            MuscleRow(g, (t.sets[g] ?: 0) / p.weeks, aims[g] ?: g.aim, (t.work[g] ?: 0) / p.weeks, (t.holds[g] ?: 0) / p.weeks, (t.warm[g] ?: 0) / p.weeks)
        }

    class Lagging(val row: MuscleRow, val exercise: String, val addPerSession: Int, val resultPerWeek: Int)

    /**
     * The group furthest below its aim (under 75% of it), with a concrete fix: sets to add to each gym session so the week reaches 75% of the aim.
     * Null when every group is at 75% or more.
     */
    fun lagging(rows: List<MuscleRow>, t: Tally, p: Period): Lagging? {
        val r = rows.filter { it.aim > 0 && it.ratio < 0.75 - 1e-9 }.minByOrNull { it.ratio } ?: return null
        val spw = (t.sessions / p.weeks).let { Math.rint(it).toInt() }.coerceIn(1, 7)
        val cur = r.shown
        val goal = ceil(r.aim * 0.75).toInt()
        val add = ceil((goal - cur).coerceAtLeast(1).toDouble() / spw).toInt().coerceAtLeast(1)
        return Lagging(r, (t.titles[r.group] ?: r.group.sample).substringBefore(" (").lowercase(Locale.US), add, cur + add * spw)
    }
}
