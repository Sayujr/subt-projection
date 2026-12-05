package dev.subt.trainingwidget

import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.IsoFields
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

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
        val next = if (compound) null else GymRules.nextTarget(kind, work, step)?.next
        val d = topW - lastTop
        fun aim() = next?.let { " · aim ${max(2, work.size)}×${GymRules.DOUBLE_TOP} @ ${Gym.n1(it)}" } ?: ""
        val text = when {
            dot == Dot.AMBER -> "↑ heavier but RPE ${Gym.n1(topRpe!!)} > ${Gym.n1(cap)} · keep ${Gym.n1(Math.rint(topW))}"
            heavier -> "↑ +${Gym.n1(Math.rint(d))} lb · overload ✓" + (if (dot == Dot.GREY) " · inside the range" else "") +
                (next?.let { if (it > topW + 0.1) " · next ${Gym.n1(it)}" else " · repeat ${Gym.n1(Math.rint(topW))}" } ?: "")
            moreReps -> "= same weight, +${topReps - lastReps} reps · overload ✓" + aim()
            topW < lastTop - 0.5 -> "↓ lighter than last time (${Gym.n1(Math.rint(lastTop))}) · ${Gym.n1(Math.rint(topW))} is the new target"
            else -> "= held" + (if (cnt.holds > 0) " · ${cnt.holds} hold${if (cnt.holds == 1) "" else "s"}" else "") + aim()
        }
        return ExResult(title, compound, cls, cnt, work, topSets.last(), topRpe, topReps, true, lastTop, lastTop, hi, dot, overloaded, next, text, trend)
    }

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

    class Bucket(val label: String, val value: Double, val start: LocalDate)

    /** The last [n] ISO weeks ending with the week of [today] (weeks without a session are 0). */
    fun weekly(stats: List<SessionStat>, today: LocalDate, metric: Metric, n: Int = 6): List<Bucket> {
        val cur = Gym.weekStart(today)
        return (n - 1 downTo 0).map { k ->
            val ws = cur.minusWeeks(k.toLong())
            Bucket("W${ws.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)}", stats.filter { Gym.weekStart(it.date) == ws }.sumOf { value(it, metric) }, ws)
        }
    }

    /** The last [n] calendar months ending with the month of [today] (the current one is partial). */
    fun monthly(stats: List<SessionStat>, today: LocalDate, metric: Metric, n: Int = 6): List<Bucket> {
        val cur = today.withDayOfMonth(1)
        return (n - 1 downTo 0).map { k ->
            val ms = cur.minusMonths(k.toLong())
            Bucket(ms.month.getDisplayName(TextStyle.SHORT, Locale.US), stats.filter { it.date.year == ms.year && it.date.month == ms.month }.sumOf { value(it, metric) }, ms)
        }
    }

    // ---------------------------------------------------------------- muscle groups

    enum class Group(val label: String, val aim: Int, val sample: String) {
        QUADS("Quads", 14, "leg extension"), HAMSTRINGS("Hamstrings", 12, "leg curl"), GLUTES("Glutes", 8, "glute drive"), CALVES("Calves", 8, "calf raise"),
        BACK("Back", 10, "seated row"), CHEST("Chest", 8, "chest press"), SHOULDERS("Shoulders", 6, "shoulder press"), CORE("Core", 6, "crunch")
    }

    /** Hevy's primary_muscle_group values that are not one of the eight groups (arms and the like): left out of the card, no table lookup. */
    private val HEVY_IGNORED = setOf("biceps", "triceps", "forearms", "cardio", "neck")

    private fun fromHevy(p: String): Group? = when (p) {
        "quadriceps", "adductors" -> Group.QUADS
        "hamstrings" -> Group.HAMSTRINGS
        "glutes", "abductors" -> Group.GLUTES
        "calves" -> Group.CALVES
        "lats", "upper_back", "lower_back", "traps" -> Group.BACK
        "chest" -> Group.CHEST
        "shoulders" -> Group.SHOULDERS
        "abdominals" -> Group.CORE
        else -> null
    }

    /** Built-in table, first match wins (null = an exercise that is deliberately not counted, such as arms). */
    private val TABLE: List<Pair<List<String>, Group?>> = listOf(
        listOf("bicep", "tricep", "forearm", "wrist") to null,
        listOf("pallof", "crunch", "ab machine", "abdominal", "plank", "sit up", "sit-up", "situp", "leg raise", "core", "woodchop") to Group.CORE,
        listOf("leg extension", "leg press", "squat", "lunge", "adduct", "step up", "step-up", "sissy") to Group.QUADS,
        listOf("leg curl", "hamstring", "romanian", "stiff leg", "good morning", "nordic") to Group.HAMSTRINGS,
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

    class Tally(val sets: Map<Group, Int>, val titles: Map<Group, String>, val sessions: Int)

    /** Work sets per group over [from]..[to] (inclusive). [muscles]: Hevy template id to primary muscle group. */
    fun tally(all: List<HevyWorkout>, from: LocalDate, to: LocalDate, muscles: Map<String, String>, zone: ZoneId = ZoneId.systemDefault()): Tally {
        val sets = HashMap<Group, Int>()
        val titleCount = HashMap<Group, HashMap<String, Int>>()
        var sessions = 0
        for (w in all) {
            val d = w.date(zone) ?: continue
            if (d.isBefore(from) || d.isAfter(to)) continue
            sessions++
            for (e in w.exercises) {
                val g = groupOf(e.title, muscles[e.templateId]) ?: continue
                val n = counts(e.logs, Gym.liftOfExercise(e.title) != null).work
                if (n <= 0) continue
                sets[g] = (sets[g] ?: 0) + n
                val tc = titleCount.getOrPut(g) { HashMap() }
                tc[e.title] = (tc[e.title] ?: 0) + n
            }
        }
        return Tally(sets, titleCount.mapValues { (_, m) -> m.maxByOrNull { it.value }!!.key }, sessions)
    }

    class Period(val label: String, val from: LocalDate, val to: LocalDate) {
        val weeks: Double get() = (to.toEpochDay() - from.toEpochDay() + 1) / 7.0
    }

    /** The month the card covers: the current month once it is two weeks in, else the month before. */
    fun period(today: LocalDate): Period {
        val first = today.withDayOfMonth(1)
        return if (today.dayOfMonth < 14) {
            val pf = first.minusMonths(1)
            Period(pf.month.getDisplayName(TextStyle.FULL, Locale.US), pf, first.minusDays(1))
        } else Period(first.month.getDisplayName(TextStyle.FULL, Locale.US), first, today)
    }

    enum class Level { GOOD, LOW, RED }

    class MuscleRow(val group: Group, val perWeek: Double, val aim: Int) {
        val ratio: Double get() = if (aim <= 0) 1.0 else perWeek / aim
        /** Green from 75% of the aim, amber from 50%, red under half. */
        val level: Level get() = when { ratio >= 0.75 - 1e-9 -> Level.GOOD; ratio >= 0.5 - 1e-9 -> Level.LOW; else -> Level.RED }
        val shown: Int get() = Math.rint(perWeek).toInt()
    }

    fun muscleRows(t: Tally, p: Period, aims: Map<Group, Int>): List<MuscleRow> =
        Group.entries.map { g -> MuscleRow(g, (t.sets[g] ?: 0) / p.weeks, aims[g] ?: g.aim) }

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
