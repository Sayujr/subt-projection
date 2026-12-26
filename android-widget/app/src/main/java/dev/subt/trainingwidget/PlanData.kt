package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/**
 * What the Plan tab's "This week" card shows, from the cached snapshot only (nothing is fetched or computed beyond what the app
 * already does): week load done / planned (intervals.icu's values, weighted by [LoadFactors] like the Today checklist), run distance
 * done of planned, Sunday's projected Form (intervals.icu's convention, [FormCalc.shown]) and one row per day Monday to Sunday. Pure; no Android.
 */
object PlanData {
    enum class Mark { DONE, TODAY, UPCOMING, MISSED, REST }

    /** [open] = the day's sessions not done yet (what a tap can open). */
    class DayRow(val date: LocalDate, val mark: Mark, val names: String, val seconds: Int, val load: Int, val open: List<Workout>)

    class Week(
        val monday: LocalDate, val loadDone: Int, val loadPlan: Int, val runDoneM: Double, val runPlanM: Double,
        val sundayForm: Double?, val days: List<DayRow>,
    )

    private fun isRun(w: Workout) = w.type.contains("Run", ignoreCase = true)
    private fun dateOf(s: String) = runCatching { LocalDate.parse(s) }.getOrNull()

    fun mondayOf(today: LocalDate): LocalDate = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /** Done run distance (m) and planned run distance (m) of [wk] (planned as the Week screen's distance chart counts it). */
    fun runMeters(wk: List<Workout>): Pair<Double, Double> {
        val runs = wk.filter { isRun(it) }
        val done = runs.filter { it.status == WorkoutStatus.DONE }.sumOf { it.distanceM }
        val plan = runs.sumOf { WeekMetrics.plannedOf(WeekMetrics.Metric.DIST, it) ?: 0.0 }
        return done to plan
    }

    /** Projected (or finished) Form on [sunday] as intervals.icu shows it, or null when neither the days nor the projection reach it. */
    fun sundayForm(s: Snapshot, sunday: LocalDate): Double? =
        (s.days + s.proj).lastOrNull { it.date == sunday.toString() }?.shownForm

    fun week(s: Snapshot): Week {
        val today = dateOf(s.today) ?: LocalDate.now()
        val monday = mondayOf(today)
        val wk = s.week
        val loadDone = LoadFactors.sum(wk.filter { it.status == WorkoutStatus.DONE })
        val loadPlan = LoadFactors.sum(wk) { if (it.status == WorkoutStatus.DONE) maxOf(it.plannedLoad, it.load) else it.load }
        val (runDone, runPlan) = runMeters(wk)
        val days = (0 until 7).map { i ->
            val d = monday.plusDays(i.toLong())
            val ws = wk.filter { it.date == d.toString() }
            val open = ws.filter { it.status != WorkoutStatus.DONE }
            val mark = when {
                d == today -> Mark.TODAY
                ws.isEmpty() -> Mark.REST
                d.isBefore(today) -> if (open.isEmpty()) Mark.DONE else Mark.MISSED
                else -> Mark.UPCOMING
            }
            DayRow(d, mark, ws.joinToString(" · ") { it.name }, ws.sumOf { it.seconds }, ws.sumOf { it.load }, open)
        }
        return Week(monday, loadDone, loadPlan, runDone, runPlan, sundayForm(s, monday.plusDays(6)), days)
    }

    /** "1h02 · 42", "1h02" or "42"; empty for a day with nothing. */
    fun dayMeta(r: DayRow): String = listOfNotNull(
        if (r.seconds > 0) Fmt.durSec(r.seconds) else null,
        if (r.load > 0) r.load.toString() else null,
    ).joinToString(" · ")

    /** A day row opens the details sheet when it still has a session to do (today or later). */
    fun tappable(r: DayRow): Boolean = r.open.isNotEmpty() && r.mark != Mark.MISSED
}

/** The order of day groups in the session lists. */
object SessionOrder {
    /** [byDay] with [today] first, then the days before it newest first, then the days to come in date order. */
    fun <T> newestFirst(byDay: Map<String, T>, today: String): List<Pair<String, T>> {
        val (to, past) = byDay.keys.partition { it > today }
        return (past.sortedDescending() + to.sorted()).map { it to byDay.getValue(it) }
    }
}
