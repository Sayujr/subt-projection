package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Step streaks, pure (no Android). Source: intervals.icu wellness `steps` (synced from the watch), kept on the device by [StepsStore].
 *
 * Main streaks are weekly averages: the Mon–Sun average steps per day reaching 5k, 10k or 20k. A week's average is its total over the days
 * that have a count (a day the watch didn't sync doesn't drag it down); a week with no count at all is skipped (doesn't count, doesn't break).
 * This week is still in progress: it keeps the streak alive and adds to it only once it's complete (never mid-week); until then it shows as
 * "on pace" or "at risk", judged on the completed days (today only from 21:00, or once it already passes the line). Day streaks (a day passing the line) stay as
 * small chips; today keeps a day streak alive while it's still in progress. Steps never add training load by themselves ([ProxyWalk] is separate).
 */
object Steps {
    val LINES = listOf(5000, 10000, 20000)
    /** The line on the Today pill and the travel target. */
    const val PILL_LINE = 10000
    const val TRAVEL_LINE = 20000

    fun monday(d: LocalDate): LocalDate = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    data class WeekAvg(val monday: LocalDate, val total: Int, val days: Int, val complete: Boolean) {
        val avg: Double get() = if (days > 0) total.toDouble() / days else 0.0
    }

    /** Every Mon–Sun week from the first one with a count up to this week, oldest first. */
    fun weeks(steps: Map<LocalDate, Int>, today: LocalDate): List<WeekAvg> {
        val first = steps.keys.filter { !it.isAfter(today) }.minOrNull() ?: return emptyList()
        val out = ArrayList<WeekAvg>()
        var m = monday(first)
        val thisMon = monday(today)
        while (!m.isAfter(thisMon)) {
            var total = 0; var days = 0
            for (k in 0L..6L) {
                val d = m.plusDays(k)
                if (d.isAfter(today)) break
                steps[d]?.let { total += it; days++ }
            }
            out += WeekAvg(m, total, days, m.plusDays(6).isBefore(today))
            m = m.plusWeeks(1)
        }
        return out
    }

    data class Streak(val current: Int, val best: Int)

    /** Weekly-average streak at [line]: complete weeks passing in a row up to last week (weeks without a count skipped). The week in progress never adds. */
    fun weekStreak(weeks: List<WeekAvg>, line: Int): Streak {
        var best = 0; var run = 0
        for (w in weeks.filter { it.complete && it.days > 0 }) {
            if (w.avg >= line) { run++; best = maxOf(best, run) } else run = 0
        }
        return Streak(run, best)
    }

    /** Day streak at [line]: days passing in a row up to today (today counts once it passes; until then it keeps the streak alive). */
    fun dayStreak(steps: Map<LocalDate, Int>, today: LocalDate, line: Int): Streak {
        val first = steps.keys.filter { !it.isAfter(today) }.minOrNull() ?: return Streak(0, 0)
        var best = 0; var run = 0
        var d = first
        while (d.isBefore(today)) {
            if ((steps[d] ?: 0) >= line) { run++; best = maxOf(best, run) } else run = 0
            d = d.plusDays(1)
        }
        if ((steps[today] ?: 0) >= line) { run++; best = maxOf(best, run) }
        return Streak(run, best)
    }

    /** From this hour (local) today's count is taken as the day's total. */
    const val DAY_DONE_HOUR = 21

    /**
     * This week so far: [total] steps and [days] with a count (today's partial count included), [daysLeft] after today, and the per-day
     * average still needed per line. [avg] and [avgFor] judge the pace on completed days only: today joins from [DAY_DONE_HOUR], or (for a
     * line) once it already passes it, so a partial day never drags the week to "at risk".
     */
    data class Pace(
        val total: Int, val days: Int, val avg: Double, val daysLeft: Int, val need: Map<Int, Int>,
        val doneTotal: Int = total, val doneDays: Int = days, val today: Int? = null, val todayDone: Boolean = true,
    ) {
        private fun todayIn(line: Int) = today != null && (todayDone || today >= line)
        fun daysFor(line: Int): Int = doneDays + if (todayIn(line)) 1 else 0
        fun avgFor(line: Int): Double = daysFor(line).let { n -> if (n > 0) (doneTotal + if (todayIn(line)) today!! else 0).toDouble() / n else 0.0 }
    }

    /** [nowHour]: the local hour (today counts in full from [DAY_DONE_HOUR]; the default treats the day as complete). */
    fun pace(steps: Map<LocalDate, Int>, today: LocalDate, nowHour: Int = 24): Pace {
        val m = monday(today)
        var total = 0; var days = 0
        var doneTotal = 0; var doneDays = 0
        for (k in 0L..6L) {
            val d = m.plusDays(k)
            if (d.isAfter(today)) break
            steps[d]?.let { total += it; days++; if (d.isBefore(today)) { doneTotal += it; doneDays++ } }
        }
        val elapsed = (ChronoUnit.DAYS.between(m, today) + 1).toInt()
        val left = 7 - elapsed
        val todayDone = nowHour >= DAY_DONE_HOUR
        val t = steps[today]
        // what the rest of the week needs to average for the week's total to reach line × 7 (on Sunday: what today still needs); while
        // today isn't done it is one of the days still to walk
        val need = LINES.associateWith { line ->
            val rest = left + if (todayDone || (t ?: 0) >= line) 0 else 1
            (line * 7 - total).coerceAtLeast(0).let { if (rest > 0) ceil(it.toDouble() / rest).toInt() else it }
        }
        val cDays = doneDays + if (t != null && todayDone) 1 else 0
        val cTotal = doneTotal + if (t != null && todayDone) t else 0
        return Pace(total, days, if (cDays > 0) cTotal.toDouble() / cDays else 0.0, left, need, doneTotal, doneDays, t, todayDone)
    }

    enum class Pill { ON_PACE, AT_RISK, ENDED }

    /**
     * The Today pill: red "ended" when the last complete week (with a count) missed [line]; amber "at risk" while this week's average over its
     * completed days ([Pace.avgFor]) is under it; on pace otherwise (also while no day of the week is complete yet).
     */
    fun pill(weeks: List<WeekAvg>, pace: Pace, line: Int = PILL_LINE): Pill {
        val last = weeks.lastOrNull { it.complete && it.days > 0 }
        if (last != null && last.avg < line) return Pill.ENDED
        if (pace.daysFor(line) == 0) return Pill.ON_PACE
        return if (pace.avgFor(line) < line) Pill.AT_RISK else Pill.ON_PACE
    }

    /** "👟 10k · 37 wk", "👟 10k · 37 wk · at risk", "👟 10k · ended". */
    fun pillText(p: Pill, weeks: Int): String = when (p) {
        Pill.ON_PACE -> "👟 10k · $weeks wk"
        Pill.AT_RISK -> "👟 10k · $weeks wk · at risk"
        Pill.ENDED -> "👟 10k · ended"
    }

    // ---------------------------------------------------------------- the week target on the Today pill

    /** Above this a day's need is out of reach: the pill moves down to the next line. */
    const val MAX_NEED_PER_DAY = 40000

    /**
     * This week's target for the Today pill: [line] (5k / 10k / 20k), the average [avg] over the finished days (Monday to yesterday, a day
     * without a count as 0: never overstated; none on Monday, [hasAvg] false), [pct] of the line (capped at 100), and [need] a day for the rest
     * of the week, today included with its count so far (rounded down to 0.1k). [missed]: even 5k can't be reached any more.
     */
    data class WeekTarget(val line: Int, val avg: Double, val pct: Int, val need: Int, val onPace: Boolean, val missed: Boolean, val hasAvg: Boolean = true)

    /** Steps the rest of the week (today included, [daysLeft] days) needs a day for the week to reach [line] × 7, rounded down to 100. */
    fun needPerDay(line: Int, total: Int, daysLeft: Int): Int {
        val rest = (line * 7 - total).coerceAtLeast(0)
        if (daysLeft <= 0) return rest
        return (rest / daysLeft) / 100 * 100
    }

    /** The highest line still within reach this week (a need of at most [MAX_NEED_PER_DAY] a day); 5k marked missed when none is. */
    fun weekTarget(steps: Map<LocalDate, Int>, today: LocalDate): WeekTarget {
        val m = monday(today)
        val elapsed = (ChronoUnit.DAYS.between(m, today) + 1).toInt()
        var total = 0
        for (k in 0 until elapsed) total += steps[m.plusDays(k.toLong())] ?: 0
        // the average (and so % and on pace) counts finished days only, Monday to yesterday: today's partial count would pull it down
        val finished = elapsed - 1
        var doneTotal = 0
        for (k in 0 until finished) doneTotal += steps[m.plusDays(k.toLong())] ?: 0
        val avg = if (finished > 0) doneTotal.toDouble() / finished else 0.0
        val left = 8 - elapsed
        val line = LINES.lastOrNull { (it * 7 - total).coerceAtLeast(0).toDouble() / left <= MAX_NEED_PER_DAY }
        val l = line ?: LINES.first()
        return WeekTarget(l, avg, minOf(100, floor(avg * 100 / l).toInt()), needPerDay(l, total, left), finished > 0 && avg >= l, line == null, finished > 0)
    }

    /**
     * Today against the week's [line]: [need] = what the week still needs (finished days, Monday to yesterday) ÷ the days left today included,
     * rounded down to 0.1k; [expected] = the share of [need] an even pace from [PACE_FROM] to [PACE_TO] would have by [nowMin] (minutes after
     * midnight); [done] = today's count so far.
     */
    data class TodayPace(val need: Int, val done: Int, val expected: Int) {
        val met: Boolean get() = need > 0 && done >= need
        val diff: Int get() = done - expected
        val frac: Float get() = if (need <= 0) 1f else (done.toFloat() / need).coerceIn(0f, 1f)
        val paceFrac: Float get() = if (need <= 0) 1f else (expected.toFloat() / need).coerceIn(0f, 1f)
    }
    const val PACE_FROM = 7 * 60
    const val PACE_TO = 21 * 60

    fun todayPace(steps: Map<LocalDate, Int>, today: LocalDate, line: Int, nowMin: Int): TodayPace {
        val m = monday(today)
        val elapsed = (ChronoUnit.DAYS.between(m, today) + 1).toInt()
        var doneTotal = 0
        for (k in 0 until elapsed - 1) doneTotal += steps[m.plusDays(k.toLong())] ?: 0
        val need = needPerDay(line, doneTotal, 8 - elapsed)
        val share = ((nowMin - PACE_FROM).toDouble() / (PACE_TO - PACE_FROM)).coerceIn(0.0, 1.0)
        return TodayPace(need, steps[today] ?: 0, floor(need * share).toInt())
    }

    private fun kk(n: Int) = String.format(java.util.Locale.US, "%.1fk", floor(n / 100.0) / 10.0)

    /** "today 8.2k/25.5k · 4.5k behind", "· 1.2k ahead", "· on pace" (within 0.5k), "today ✓ 26.1k". */
    fun todayText(p: TodayPace): String = when {
        p.met -> "today ✓ ${kk(p.done)}"
        kotlin.math.abs(p.diff) < 500 -> "today ${kk(p.done)}/${kk(p.need)} · on pace"
        p.diff < 0 -> "today ${kk(p.done)}/${kk(p.need)} · ${kk(-p.diff)} behind"
        else -> "today ${kk(p.done)}/${kk(p.need)} · ${kk(p.diff)} ahead"
    }

    /** The week half of the one-line pill: "20k wk 63%", "20k wk ✓", "20k wk" (Monday, no finished day yet), "5k wk · missed". */
    fun weekShort(t: WeekTarget): String = when {
        t.missed -> "${k(t.line)} wk · missed"
        t.onPace -> "${k(t.line)} wk ✓"
        !t.hasAvg -> "${k(t.line)} wk"
        else -> "${k(t.line)} wk ${t.pct}%"
    }

    /** "20k wk 63% · need 25.5k/day", "20k wk ✓ on pace", "5k wk · missed this week". */
    fun targetText(t: WeekTarget): String = when {
        t.missed -> "${k(t.line)} wk · missed this week"
        t.onPace -> "${k(t.line)} wk ✓ on pace"
        !t.hasAvg -> "${k(t.line)} wk · need ${String.format(java.util.Locale.US, "%.1f", t.need / 1000.0)}k/day"
        else -> "${k(t.line)} wk ${t.pct}% · need ${String.format(java.util.Locale.US, "%.1f", t.need / 1000.0)}k/day"
    }

    /** The pill: the target, then the 10k weekly streak ("… · 10k streak 37 wk"). */
    fun targetPill(t: WeekTarget, streakWeeks: Int): String = "${targetText(t)} · ${k(PILL_LINE)} streak $streakWeeks wk"

    /** intervals.icu's counts with the lower Health Connect count on the days Check steps flags ([lower]): never raised. */
    fun lowered(icu: Map<LocalDate, Int>, lower: Map<LocalDate, Int>): Map<LocalDate, Int> =
        if (lower.isEmpty()) icu else icu.mapValues { (d, n) -> lower[d]?.takeIf { it in 0 until n } ?: n }

    /** Totals per calendar month ("2026-12" → steps), oldest first. */
    fun months(steps: Map<LocalDate, Int>): List<Pair<String, Int>> =
        steps.entries.groupBy { it.key.toString().take(7) }.map { (k, v) -> k to v.sumOf { it.value } }.sortedBy { it.first }

    /** Which line a day passed (0 = none, else 5000 / 10000 / 20000) for the calendar colours. */
    fun level(n: Int?): Int = LINES.lastOrNull { (n ?: 0) >= it } ?: 0

    /** "12,447". */
    fun fmt(n: Int): String = String.format(java.util.Locale.US, "%,d", n)
    fun k(line: Int): String = "${line / 1000}k"
}

/**
 * Proxy walks: steps well above an everyday baseline with no walk logged mean walking that intervals.icu doesn't know about. Never
 * overestimated: 3,000 everyday steps are taken off first, then the steps of the day's logged runs and walks (counted high: 180 a minute
 * running, 110 walking), and what's left is turned into minutes at 110 steps a minute, rounded down. Load is intervals.icu's planned
 * "40m Walk" (6): floor(minutes × 6 / 40). Only 10 minutes or more is offered.
 */
object ProxyWalk {
    const val BASELINE = 3000
    const val STEPS_PER_MIN = 110
    const val RUN_STEPS_PER_MIN = 180
    const val MIN_MINUTES = 10
    const val MAX_MINUTES = 360
    /** Travel mode adds it on its own from this hour (local), so the day's steps are mostly in. */
    const val AUTO_FROM_HOUR = 21

    fun isWalk(type: String) = type.contains("Walk", ignoreCase = true) || type.contains("Hike", ignoreCase = true)

    /** Steps already in the day's logged activities (done runs, walks and hikes), counted high so the rest is never overestimated. */
    fun loggedSteps(done: List<Workout>): Int = done.filter { it.status == WorkoutStatus.DONE }.sumOf { w ->
        val min = w.seconds / 60.0
        when {
            w.type.contains("Run", ignoreCase = true) -> (min * RUN_STEPS_PER_MIN).toInt()
            isWalk(w.type) -> (min * STEPS_PER_MIN).toInt()
            else -> 0
        }
    }

    fun minutes(steps: Int, logged: Int): Int = floor((steps - BASELINE - logged).toDouble() / STEPS_PER_MIN).toInt().coerceIn(0, MAX_MINUTES)

    fun load(minutes: Int): Int = floor(minutes * 6.0 / 40.0).toInt()

    /** Travel mode never adds more than this on its own (a bigger number means doubtful data: it waits for your tap). */
    const val AUTO_MAX_MINUTES = 240
    /** How fresh the intervals.icu week and the step count must be for a walk to be added on its own. */
    const val AUTO_FRESH_MS = 30 * 60_000L
    /** The week and the step count must come from the same refresh (this close together). */
    const val AUTO_SAME_RUN_MS = 10 * 60_000L
    /** The name of the walk the app adds (how a walk added before is found again in intervals.icu). */
    const val WALK_NAME = "Walk (from steps)"

    /**
     * Whether the walk from steps may be added on its own (travel mode, from 21:00). Any doubt means no: then it waits as "Tap to add".
     *  - the cached intervals.icu week is for [today] and at most 30 min old ([snapAt]);
     *  - the step count was synced at most 30 min ago ([stepsAt]) in the same refresh as the week (within 10 min of each other);
     *  - no run planned today is still open in the week (steps may hold a run intervals.icu doesn't show as done yet);
     *  - the minutes are at most [AUTO_MAX_MINUTES].
     */
    fun autoOk(nowMs: Long, snapAt: Long, snapDay: String, today: java.time.LocalDate, stepsAt: Long, day: List<Workout>, minutes: Int): Boolean {
        if (snapDay != today.toString()) return false
        if (nowMs - snapAt !in 0..AUTO_FRESH_MS) return false
        if (stepsAt <= 0L || nowMs - stepsAt !in 0..AUTO_FRESH_MS) return false
        if (kotlin.math.abs(snapAt - stepsAt) > AUTO_SAME_RUN_MS) return false
        if (day.any { it.type.contains("Run", ignoreCase = true) && it.status != WorkoutStatus.DONE }) return false
        return minutes in MIN_MINUTES..AUTO_MAX_MINUTES
    }

    /** A walk the app added before, among a day's activities (type, name): it is never added twice. */
    fun alreadyAdded(rows: List<Pair<String, String>>): Boolean = rows.any { (type, name) -> isWalk(type) && name.trim() == WALK_NAME }

    /** A "pending" mark (a write whose answer never came) older than this is checked again on the next refresh. */
    const val PENDING_RETRY_MS = 10 * 60_000L

    /** Whether a mark "pending:<ms>" (or an old bare "pending") is due for the check (and a retry when nothing was added). */
    fun pendingDue(mark: String?, nowMs: Long): Boolean {
        if (mark == null || !mark.startsWith("pending")) return false
        val at = mark.substringAfter(':', "").toLongOrNull() ?: return true
        return nowMs - at >= PENDING_RETRY_MS
    }

    /** Minutes to add for the day, or null when it's under [MIN_MINUTES] (or the logged walks already cover it). */
    fun proposal(steps: Int?, dayDone: List<Workout>): Int? {
        val s = steps ?: return null
        val m = minutes(s, loggedSteps(dayDone))
        return m.takeIf { it >= MIN_MINUTES }
    }
}
