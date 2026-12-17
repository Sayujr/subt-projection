package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The plan widgets' pure rules (no Android): the 18:00 start-by countdown, the after-18:00 switch, the "risk of no run today" from your
 * own history (intervals.icu runs and planned runs), the pre-race hiding and the per-element toggles. Rendering is in [PlanWidgets].
 */
object PlanCalc {
    /** "Ideally done by" line. */
    const val DEADLINE_MIN = 18 * 60
    /** Missed line (as the rest of the app: a run still counts until 21:00). */
    const val LATE_MIN = 21 * 60
    /** Day bar range, hours. */
    const val BAR_FROM_H = 6
    const val BAR_TO_H = 22
    /** Buffer when no ready time is set, and the extra on a gym day. */
    const val MIN_BUFFER = 10
    const val GYM_EXTRA = 15

    // ---------------------------------------------------------------- start by

    /** Warm-up / getting-ready buffer: your ready time (at least [MIN_BUFFER]) plus [GYM_EXTRA] when a gym session is planned today. */
    fun bufferMin(readyMin: Int, gymDay: Boolean): Int = maxOf(readyMin, MIN_BUFFER) + if (gymDay) GYM_EXTRA else 0

    /** Start-by time (minutes after midnight) to finish the run by [deadline]. */
    fun startBy(runMin: Int, bufferMin: Int, deadline: Int = DEADLINE_MIN): Int = deadline - runMin.coerceAtLeast(0) - bufferMin.coerceAtLeast(0)

    /** Minutes left until [startBy] (negative once it has passed). */
    fun leftMin(startBy: Int, nowMin: Int): Int = startBy - nowMin

    /** After the 18:00 line the widgets show the fallback instead of the countdown. */
    fun afterGoal(nowMin: Int): Boolean = nowMin >= DEADLINE_MIN

    fun hhmm(min: Int): String { val m = Math.floorMod(min, 24 * 60); return String.format(Locale.US, "%02d:%02d", m / 60, m % 60) }

    /** "1h40", "45m". */
    fun dur(min: Int): String = Fmt.dur(min)

    // ---------------------------------------------------------------- units

    fun fahrenheit(c: Double): Int = (c * 9.0 / 5.0 + 32.0).roundToInt()

    /** "52°F (11°C)". */
    fun temp(c: Double): String = "${fahrenheit(c)}°F (${c.roundToInt()}°C)"

    /** "6.1k". */
    /** "20k", "15k", "12.5k" for a steps target. */
    fun kTarget(n: Int): String = if (n % 1000 == 0) "${n / 1000}k" else kSteps(n)

    /** Waking hours start at 07:00 for the steps pace. */
    const val WAKE_MIN = 7 * 60

    /**
     * Steps per hour still needed to reach [target] by [endMin] (21:00) from [nowMin] (not before 07:00): the steps left over the waking
     * hours left. [busyMin]: minutes of busy times still ahead (they don't count as walking time). Null when the target is met or the day is over.
     */
    fun stepsPerHour(steps: Int, target: Int, nowMin: Int, endMin: Int = LATE_MIN, busyMin: Int = 0): Int? {
        val left = target - steps
        if (left <= 0) return null
        val mins = endMin - maxOf(nowMin, WAKE_MIN) - busyMin.coerceAtLeast(0)
        if (mins <= 0) return null
        return (left * 60.0 / maxOf(mins, 30)).roundToInt()
    }

    /** "~1.6k steps/hour to 20k", or null when met or after 21:00. Only ever what's left, never "behind". [busyMin]: see [stepsPerHour]. */
    fun paceText(steps: Int, target: Int, nowMin: Int, busyMin: Int = 0): String? =
        stepsPerHour(steps, target, nowMin, busyMin = busyMin)?.let { "~${kSteps(it)} steps/hour to ${kTarget(target)}" }

    /** "13.9k to go" or "✓ 20k". */
    fun toGoText(steps: Int, target: Int): String = if (steps >= target) "✓ ${kTarget(target)}" else "${kSteps(target - steps)} to go"

    fun kSteps(n: Int): String = if (n >= 1000) String.format(Locale.US, "%.1fk", n / 1000.0) else n.toString()

    // ---------------------------------------------------------------- heatmap

    /** Strava's global heatmap (running, dark) centred on the place, coordinates rounded to 3 decimals. */
    fun heatmapUrl(lat: Double, lon: Double): String =
        "https://www.strava.com/maps/global-heatmap?style=dark&sport=Run&gColor=hot&gOpacity=100#14/" +
            String.format(Locale.US, "%.3f/%.3f", lat, lon)

    // ---------------------------------------------------------------- risk of no run today

    /** One past day: a run was planned on it, and the start (minutes after midnight) of its first run, null when there was none. */
    data class DayRec(val date: LocalDate, val planned: Boolean, val firstRunMin: Int?)

    enum class Level(val word: String) { LOW("Low"), MEDIUM("Medium"), HIGH("High") }

    data class Risk(
        /** Chance of no run today, 0..1. */
        val p: Double,
        val level: Level,
        /** Past days it is based on, and how many of them had no run. */
        val n: Int,
        val missed: Int,
        /** True: the same day type (weekday / weekend); false: all days (too few of the same type). */
        val sameType: Boolean,
        val weekend: Boolean,
        /** The hour the history was cut at ("after 17:00"). */
        val cutMin: Int,
    ) {
        val ranPct: Int get() = if (n > 0) (100.0 * (n - missed) / n).roundToInt() else 0
        val pct: Int get() = (p * 100).roundToInt()
    }

    const val HISTORY_DAYS = 120L
    const val MIN_DAYS = 8
    /** Pseudo-days of the plain average mixed in (shrinkage when the matching days are few). */
    const val PRIOR_WEIGHT = 4.0
    /** Share of the remaining "ran" chance lost when only the night run / treadmill is left. */
    const val FALLBACK_ONLY_BUMP = 0.15
    const val LOW_BELOW = 0.25
    const val HIGH_ABOVE = 0.55

    fun isWeekend(d: LocalDate) = d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY

    fun level(p: Double): Level = when {
        p < LOW_BELOW -> Level.LOW
        p > HIGH_ABOVE -> Level.HIGH
        else -> Level.MEDIUM
    }

    /**
     * Risk of no run today, from [history]: the past [HISTORY_DAYS] days with a planned run whose run had not started by this hour, of the
     * same day type (weekday / weekend; all such days when fewer than [MIN_DAYS]); risk = the share of them with no run at all. Shrunk toward
     * the plain no-run rate of all planned days by [PRIOR_WEIGHT] pseudo-days, then raised a little when [onlyFallbackLeft] (no outdoor
     * window left today, only the night run or the treadmill). Null without any planned day in the history.
     */
    fun risk(history: List<DayRec>, today: LocalDate, nowMin: Int, onlyFallbackLeft: Boolean): Risk? {
        val from = today.minusDays(HISTORY_DAYS)
        val planned = history.filter { it.planned && it.date.isBefore(today) && !it.date.isBefore(from) }.distinctBy { it.date }
        if (planned.isEmpty()) return null
        val cut = (nowMin / 60) * 60
        fun notStarted(r: DayRec) = r.firstRunMin == null || r.firstRunMin >= cut
        val weekend = isWeekend(today)
        val same = planned.filter { isWeekend(it.date) == weekend && notStarted(it) }
        val sameType = same.size >= MIN_DAYS
        val pool = if (sameType) same else planned.filter { notStarted(it) }
        if (pool.isEmpty()) return null
        val missed = pool.count { it.firstRunMin == null }
        val prior = planned.count { it.firstRunMin == null }.toDouble() / planned.size
        var p = (missed + PRIOR_WEIGHT * prior) / (pool.size + PRIOR_WEIGHT)
        if (onlyFallbackLeft) p += (1 - p) * FALLBACK_ONLY_BUMP
        p = p.coerceIn(0.0, 1.0)
        return Risk(p, level(p), pool.size, missed, sameType, weekend, cut)
    }

    private fun typeWord(r: Risk) = if (!r.sameType) "" else if (r.weekend) "weekends " else "weekdays "

    /** "after 18:00 you've run 59% of the time" (with "on weekdays" when it is the same day type). */
    fun reason(r: Risk): String =
        (if (r.sameType) "on ${typeWord(r).trim()} " else "") + "after ${hhmm(r.cutMin)} you've run ${r.ranPct}% of the time"

    /** "Weekdays after 17:00: you skip 4 of 10". */
    fun reasonShort(r: Risk): String =
        (if (r.sameType) typeWord(r).trim().replaceFirstChar { it.uppercase() } + " after " else "After ") + "${hhmm(r.cutMin)}: you skip ${r.missed} of ${r.n}"

    /** "LOW (18%)" or "LOW" without the percentage. */
    fun levelText(r: Risk, showPct: Boolean): String = r.level.word.uppercase(Locale.US) + if (showPct) " (${r.pct}%)" else ""

    /** The whole risk line: "Risk of no run today: LOW (18%) · after … · streak 12 d". */
    fun riskLine(r: Risk, showPct: Boolean, streak: Int?): String =
        "Risk of no run today: ${levelText(r, showPct)} · ${reason(r)}" + (streak?.takeIf { it > 0 }?.let { " · streak $it d" } ?: "")

    /** Risk lines hide from [PhaseNotify.POSITIVE_ONLY_DAYS] before an A / B / C race through race day (positive-only rule). */
    fun showRisk(profile: PhaseNotify.Profile): Boolean = profile != PhaseNotify.Profile.PRE_RACE && profile != PhaseNotify.Profile.RACE_DAY

    /** Same rule from the days to the next A / B / C race (0 = race day; null = none ahead). */
    fun showRisk(daysToRace: Int?): Boolean = daysToRace == null || daysToRace !in 0..PhaseNotify.POSITIVE_ONLY_DAYS

    // ---------------------------------------------------------------- history from intervals.icu rows

    /**
     * Builds the day records from intervals.icu: [plannedRunDates] (dates of planned Run workouts) and [runStarts] (every run activity's local
     * start "yyyy-MM-ddTHH:mm:ss"). Only days with a planned run are kept (the others don't count either way).
     */
    fun days(plannedRunDates: Collection<LocalDate>, runStarts: Collection<String>): List<DayRec> {
        val first = HashMap<LocalDate, Int>()
        for (s in runStarts) {
            val d = runCatching { LocalDate.parse(s.take(10)) }.getOrNull() ?: continue
            val min = if (s.length >= 16 && s[10] == 'T') (s.substring(11, 13).toIntOrNull() ?: 0) * 60 + (s.substring(14, 16).toIntOrNull() ?: 0) else 0
            first[d] = minOf(first[d] ?: min, min)
        }
        return plannedRunDates.distinct().sorted().map { DayRec(it, true, first[it]) }
    }

    /**
     * [days] plus the days with a run but nothing planned (planned = false), so the widgets can show every run day and the hours your runs
     * start. The risk only ever counts planned days, so these change nothing there.
     */
    fun allDays(plannedRunDates: Collection<LocalDate>, runStarts: Collection<String>): List<DayRec> {
        val planned = days(plannedRunDates, runStarts)
        val have = planned.map { it.date }.toSet()
        val extra = days(runStarts.mapNotNull { s -> runCatching { LocalDate.parse(s.take(10)) }.getOrNull() }.filter { it !in have }, runStarts)
            .map { it.copy(planned = false) }
        return (planned + extra).sortedBy { it.date }
    }

    // ---------------------------------------------------------------- toggles

    /** Settings → Widgets: what the plan widgets show. All on by default. */
    data class Toggles(
        val risk: Boolean = true,
        val bar: Boolean = true,
        val weather: Boolean = true,
        val steps: Boolean = true,
        val heatmap: Boolean = true,
        val countdown: Boolean = true,
        val pct: Boolean = true,
        /** Heatmap › / Today's plan › / Go › on A and E. */
        val buttons: Boolean = true,
        /** "→ Y% if you start by HH:MM" in the risk line. */
        val arrow: Boolean = true,
        /** D: the last 14 days as dots and the hours your runs start (off: the traffic light). */
        val trend: Boolean = true,
        /** Smart widget: the progress ring. */
        val smartRing: Boolean = true,
        /** Week strip: minutes / LR under each day. */
        val weekMin: Boolean = true,
        /** Trip strip: the "today: day N · next move" line. */
        val tripLine: Boolean = true,
        /** Training Today (auto): travel content while travelling. */
        val auto: Boolean = true,
        /** "Race in N days · Taper on track ✓" in the last days before a race. */
        val prerace: Boolean = true,
        /** H: the behind-pace figure and the walk nudge. */
        val pace: Boolean = true,
        /** E: the route map thumbnail. */
        val map: Boolean = true,
    )

    enum class Part { COUNTDOWN, WEATHER, BAR, RISK, STEPS, HEATMAP }

    /**
     * Which optional parts show: each needs its toggle on and something to show ([has]); the risk line also hides before a race. Parts not
     * returned are removed from the layout (GONE), so nothing leaves a gap.
     */
    fun visible(t: Toggles, has: Set<Part>, riskAllowed: Boolean): Set<Part> = has.filter { p ->
        when (p) {
            Part.COUNTDOWN -> t.countdown
            Part.WEATHER -> t.weather
            Part.BAR -> t.bar
            Part.RISK -> t.risk && riskAllowed
            Part.STEPS -> t.steps
            Part.HEATMAP -> t.heatmap
        }
    }.toSet()

    // ---------------------------------------------------------------- travel chip

    /** "build-out in 5 d" / "last day" / "build-out" for the stop chip. */
    fun tripPhaseText(today: LocalDate, tripEnd: LocalDate): String {
        val n = ChronoUnit.DAYS.between(today, tripEnd).toInt() + 1
        return when {
            n <= 0 -> "build-out"
            n == 1 -> "last day"
            else -> "build-out in $n d"
        }
    }

    /** Which normal-widget content to show now. */
    enum class Mode { DONE, REST, COUNTDOWN, FALLBACK }

    fun mode(planned: Boolean, done: Boolean, nowMin: Int): Mode = when {
        done -> Mode.DONE
        !planned -> Mode.REST
        afterGoal(nowMin) -> Mode.FALLBACK
        else -> Mode.COUNTDOWN
    }
}
