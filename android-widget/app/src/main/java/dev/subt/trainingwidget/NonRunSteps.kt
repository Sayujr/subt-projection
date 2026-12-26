package dev.subt.trainingwidget

import org.json.JSONObject
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * Non-running steps, pure (no Android). A day's non-running steps = the day's steps (intervals.icu's count, the one the app already uses)
 * minus the steps of that day's runs. While the day's count is still below its run steps (the wellness steps sync later than the run),
 * the count is shown as it is, marked "updating", instead of 0.
 *
 * A run's steps come from the intervals.icu custom activity field `RunSteps` (Garmin's total strides × 2). When a run doesn't have it, they
 * are estimated as average cadence (intervals.icu's `average_cadence`, per foot) × 2 × moving minutes, and marked "≈ estimated".
 *
 * Travel days: every step target counts non-running steps only, unless "Count running steps today" was tapped (today only; it resets
 * the next day). At home every target counts all steps. The 10k streaks always count all steps; the 7k streak counts non-running steps.
 */
object NonRunSteps {
    /** The non-running steps streak: days in a row with at least this many non-running steps. */
    const val LINE = 7000

    /** The custom activity field (top-level key on the activity JSON). */
    const val FIELD = "RunSteps"

    /** One run's steps; [estimated] when they come from cadence × time (no [FIELD] on the run). */
    data class Run(val steps: Int, val estimated: Boolean)

    /** The steps of a day's runs added up; [estimated] when any of them was estimated. */
    data class Day(val steps: Int, val estimated: Boolean)

    fun isRun(type: String) = type.contains("Run", ignoreCase = true)

    /** Steps estimated from cadence: [cadence] per foot × 2 × [movingSec] / 60, rounded; null without a cadence or a time. */
    fun estimate(cadence: Double?, movingSec: Int): Int? {
        val c = cadence?.takeIf { it > 0 && !it.isNaN() } ?: return null
        if (movingSec <= 0) return null
        return (c * 2 * movingSec / 60.0).roundToInt()
    }

    /** A run's steps: [runSteps] (the field) when there is one above 0, else the cadence estimate; null when neither is known. */
    fun ofRun(runSteps: Double?, cadence: Double?, movingSec: Int): Run? {
        runSteps?.takeIf { it > 0 && !it.isNaN() }?.let { return Run(it.roundToInt(), false) }
        return estimate(cadence, movingSec)?.let { Run(it, true) }
    }

    /** A number field or null (missing, JSON null, not a number). */
    private fun num(o: JSONObject, key: String): Double? {
        if (!o.has(key) || o.isNull(key)) return null
        val v = o.optDouble(key)
        return if (v.isNaN()) null else v
    }

    /** One intervals.icu activity → (date, run steps), or null when it isn't a run or its steps can't be known. */
    fun fromActivity(o: JSONObject): Pair<String, Run>? {
        val type = if (o.isNull("type")) "" else o.optString("type")
        if (!isRun(type)) return null
        val date = o.optString("start_date_local").take(10)
        if (date.length != 10) return null
        val moving = (num(o, "moving_time") ?: num(o, "elapsed_time") ?: 0.0).toInt()
        val r = ofRun(num(o, FIELD), num(o, "average_cadence"), moving) ?: return null
        return date to r
    }

    /**
     * The same run → its steps per day: a run past midnight is shared between its two days by the time on each side of midnight, so each day
     * loses only its own running steps. A run within one day (or without a readable start time) gives one entry.
     */
    fun daysOf(o: JSONObject): List<Pair<String, Run>> {
        val (date, run) = fromActivity(o) ?: return emptyList()
        val start = runCatching { java.time.LocalDateTime.parse(o.optString("start_date_local").take(19)) }.getOrNull() ?: return listOf(date to run)
        val sec = (num(o, "elapsed_time") ?: num(o, "moving_time") ?: 0.0).toLong()
        val before = java.time.Duration.between(start, start.toLocalDate().plusDays(1).atStartOfDay()).seconds
        if (sec <= before) return listOf(date to run)
        val first = (run.steps * (before / sec.toDouble())).roundToInt()
        return listOf(date to run.copy(steps = first), start.toLocalDate().plusDays(1).toString() to run.copy(steps = run.steps - first))
    }

    /** Runs added up per day. */
    fun perDay(runs: List<Pair<String, Run>>): Map<String, Day> =
        runs.groupBy { it.first }.mapValues { (_, l) -> Day(l.sumOf { it.second.steps }, l.any { it.second.estimated }) }

    /** The day's step count is still below its run steps: the wellness steps haven't caught up with the run yet. */
    fun updating(total: Int, runSteps: Int?): Boolean = runSteps != null && runSteps > 0 && total < runSteps

    /** A day's non-running steps: [total] minus [runSteps]; while the count is [updating], the count as it is (never a made-up 0). */
    fun nonRunning(total: Int, runSteps: Int?): Int = if (updating(total, runSteps)) total.coerceAtLeast(0) else (total - (runSteps ?: 0)).coerceAtLeast(0)

    /** Non-running steps for every day that has a count. */
    fun nonRunningMap(steps: Map<LocalDate, Int>, runs: Map<LocalDate, Day>): Map<LocalDate, Int> =
        if (runs.isEmpty()) steps else steps.mapValues { (d, n) -> nonRunning(n, runs[d]?.steps) }

    /** The 7k non-running day streak (current and best), the same rules as the other day streaks. */
    fun streak(nonRun: Map<LocalDate, Int>, today: LocalDate): Steps.Streak = Steps.dayStreak(nonRun, today, LINE)

    // ---------------------------------------------------------------- travel rule

    /** "Count running steps today" was tapped on [stored] (a date "yyyy-MM-dd"): it holds on that day only. */
    fun countRunningOn(stored: String?, today: LocalDate): Boolean = stored == today.toString()

    /** Whether [d]'s targets count non-running steps only: on a travel day, unless it's today and running steps were switched back on. */
    fun useNonRunning(d: LocalDate, today: LocalDate, travel: Boolean, countRunningToday: Boolean): Boolean =
        travel && !(d == today && countRunningToday)

    /**
     * The steps the targets count: on travel days ([isTravel]) the non-running steps, all steps on other days. [isTravel] is only asked
     * about days with a run.
     */
    fun forTargets(steps: Map<LocalDate, Int>, runs: Map<LocalDate, Day>, today: LocalDate, isTravel: (LocalDate) -> Boolean, countRunningToday: Boolean): Map<LocalDate, Int> {
        if (runs.isEmpty()) return steps
        return steps.mapValues { (d, n) ->
            val r = runs[d] ?: return@mapValues n
            if (useNonRunning(d, today, isTravel(d), countRunningToday)) nonRunning(n, r.steps) else n
        }
    }

    /** "6,100 run steps" or "≈ 6,100 run steps (estimated)". */
    fun runText(d: Day): String = if (d.estimated) "≈ ${Steps.fmt(d.steps)} run steps (estimated)" else "${Steps.fmt(d.steps)} run steps"

    /** "14,200 steps − 6,100 run steps = 8,100 non-running" (the run part marked ≈ when estimated); just the total with no run. */
    fun breakdown(total: Int, run: Day?): String =
        if (run == null || run.steps <= 0) "${Steps.fmt(total)} steps · no run"
        else if (updating(total, run.steps)) "${Steps.fmt(total)} steps · updating (${runText(run)} not in the count yet)"
        else "${Steps.fmt(total)} steps − ${runText(run)} = ${Steps.fmt(nonRunning(total, run.steps))} non-running"

    // ---------------------------------------------------------------- storage (JSON in prefs)

    fun toJson(m: Map<String, Day>): String {
        val o = JSONObject()
        for ((k, v) in m) o.put(k, JSONObject().put("s", v.steps).put("e", v.estimated))
        return o.toString()
    }

    fun fromJson(raw: String?): Map<LocalDate, Day> {
        if (raw.isNullOrBlank()) return emptyMap()
        val t = java.util.TreeMap<LocalDate, Day>()
        runCatching {
            val o = JSONObject(raw)
            for (k in o.keys()) runCatching {
                val e = o.getJSONObject(k)
                t[LocalDate.parse(k)] = Day(e.getInt("s"), e.optBoolean("e", false))
            }
        }
        return t
    }

    /** Stored days with [from]..[to] replaced by [fetched] (a day in the range with no run any more is dropped). */
    fun replaceRange(stored: Map<LocalDate, Day>, from: LocalDate, to: LocalDate, fetched: Map<String, Day>): Map<String, Day> {
        val out = java.util.TreeMap<String, Day>()
        for ((d, v) in stored) if (d.isBefore(from) || d.isAfter(to)) out[d.toString()] = v
        for ((k, v) in fetched) {
            val d = runCatching { LocalDate.parse(k) }.getOrNull() ?: continue
            if (!d.isBefore(from) && !d.isAfter(to)) out[k] = v
        }
        return out
    }
}
