package dev.subt.trainingwidget

import android.content.Context
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.roundToInt

/**
 * Load-balance streaks, judged on weekly (Mon–Sun) and monthly averages plus how you exit them.
 *
 * Form is intervals.icu's: a percentage of Fitness when the athlete setting icu_form_as_percent is on, else points ([FormCalc]); the
 * limits below are the same numbers in either unit. Load is intervals.icu's own (its week rows), never summed from activities here.
 *
 * Week passes when, over its normal days:
 *   • average Form is in the Grey zone (−10…+5)
 *   • average Fatigue ≥ fatMin × average Fitness
 *   • at exit (Sunday, or today for the current week) Fitness ≥ (1 − band) × reference peak and Form in the Grey zone
 * Day streak (relaxed, allows rest / recovery days): Fitness ≥ floor and 3-day average Form −15…+8
 *   (TT mini-taper / taper / race days pass when the floor holds).
 * Excluded from the averages (Fitness floor still applies):
 *   • TT mini-tapers: 2 days before a scheduled TT, the TT day and the day after
 *   • race tapers (A 14 · B 10 · C 5 days before), race day and the 3 days after
 * Taper and race days (and weeks that are mostly taper / race) always count as passed: they keep the
 * streak going and add to it. A Fitness dip below the race floor (0.88 × reference) is noted, not counted.
 *
 * 2nd week after an A race (days 8 to 14; week 1 stays "doesn't count, doesn't break"): judged, with relaxed limits: average Form
 * −10…+12, average Fatigue ≥ 87 % of Fitness, Fitness rising (Sunday above the Sunday before); exit rules unchanged. A pass within 2 points
 * of a limit is "Pass, borderline".
 *
 * Month passes when: average Form −12…+5, exit Fitness ≥ 97 % of entry (90 % with a race), ≤ 1 failed week.
 */
object Streaks {
    enum class Status { GREEN, AMBER, RED, TAPER_OK, TAPER_MISS, MINI, EXEMPT, NONE }

    data class DayResult(val date: LocalDate, val status: Status, val notes: List<String>, val day: Day? = null, val ref: Double? = null)
    data class WeekResult(
        val monday: LocalDate, val days: List<DayResult>, val passed: Boolean?, val green: Int, val complete: Boolean,
        val avgForm: Double?, val avgRatio: Double?, val exitCtl: Double?, val exitForm: Double?, val floor: Double?,
        val kind: String, val reasons: List<String>,
        val planned: Int? = null, val actual: Int? = null,
        /** Name of the race whose recovery window this week overlaps (null when none). A failing recovery week is passed = null. */
        val recoveryAfter: String? = null,
        /** The week is judged on the relaxed limits of the 2nd week after an A race. */
        val relaxed: Boolean = false,
        /** Passed, but within 2 points of a limit ("Pass, borderline"). */
        val borderline: Boolean = false,
    ) {
        val adherence: Double? get() = if (planned != null && actual != null && planned > 0) actual.toDouble() / planned else null
    }
    data class MonthResult(
        val month: LocalDate, val weeks: List<WeekResult>, val passed: Boolean?,
        val avgForm: Double?, val entryCtl: Double?, val exitCtl: Double?, val failedWeeks: Int, val hadRace: Boolean,
        val onPlan: Boolean = false,
    )
    /** One streak: first and last passing period, its length, and what broke it (null while it's still going). */
    data class Run(val start: LocalDate, val end: LocalDate, val length: Int, val brokenOn: LocalDate?, val brokenBy: String?)

    data class Summary(
        val days: List<DayResult>, val weeks: List<WeekResult>, val months: List<MonthResult>,
        val weekStreak: Int, val monthStreak: Int, val bestWeekStreak: Int, val thisWeek: WeekResult?,
        val dayStreak: Int = 0, val bestDayStreak: Int = 0,
        val dayRuns: List<Run> = emptyList(), val weekRuns: List<Run> = emptyList(), val monthRuns: List<Run> = emptyList(),
    )

    /** Splits a sequence of pass / fail / skip periods into streak runs. */
    private fun <T> runs(items: List<T>, date: (T) -> LocalDate, endOf: (T) -> LocalDate, pass: (T) -> Boolean?, why: (T) -> String): List<Run> {
        val out = mutableListOf<Run>()
        var first: T? = null; var last: T? = null; var n = 0
        for (it in items) {
            when (pass(it)) {
                null -> continue
                true -> { if (first == null) first = it; last = it; n++ }
                false -> {
                    if (first != null) out += Run(date(first!!), endOf(last!!), n, date(it), why(it))
                    first = null; last = null; n = 0
                }
            }
        }
        if (first != null) out += Run(date(first!!), endOf(last!!), n, null, null)
        return out
    }

    data class RaceRef(val date: LocalDate, val category: String, val name: String)

    /** Days after a race in which the body is still recovering: A race 7, B 5, C 3. */
    fun recoveryDays(category: String): Int = when (category) { "RACE_A" -> 7; "RACE_B" -> 5; else -> 3 }

    /** Days before a race that count as its taper: A 14, B 10, C 5. */
    fun taperDays(category: String): Long = when (category) { "RACE_A" -> 14L; "RACE_B" -> 10L; "RACE_C" -> 5L; else -> 0L }

    /** The race whose recovery window (the days after it) overlaps [from]..[to], most recent first; null when none. */
    fun recoveryRace(races: List<RaceRef>, from: LocalDate, to: LocalDate): RaceRef? =
        races.filter { r -> !r.date.isAfter(to) && !r.date.plusDays(recoveryDays(r.category).toLong()).isBefore(from) && r.date.isBefore(to) }
            .maxByOrNull { it.date }
    /** The A race whose 2nd week after (days 8 to 14) overlaps [from]..[to], most recent first; null when none. */
    fun secondWeekRace(races: List<RaceRef>, from: LocalDate, to: LocalDate): RaceRef? =
        races.filter { r -> r.category == "RACE_A" && !r.date.plusDays(14).isBefore(from) && !r.date.plusDays(8).isAfter(to) }.maxByOrNull { it.date }

    /** Day notes that mark the travel phases (read back by the week rules and the day streak). */
    const val TRAVEL_NOTE = "Travel day"
    const val BUILD_IN_NOTE = "Build-in (before travel)"
    const val BUILD_OUT_NOTE = "Build-out (after travel)"
    const val RACE_OUT_NOTE = "Build-out (after a race)"

    // 2nd week after an A race: fresh but building, so a little more Form is fine, Fatigue may be lower, and Fitness must rise
    const val RELAXED_FORM_MAX = 12.0
    const val RELAXED_FATIGUE_MIN = 0.87
    const val BORDERLINE_MARGIN = 2.0

    /** Names that mark a TT / race / CP test: "race", "TT", "time trial", "parkrun", "CP" / "CPT" (but not "race pace"). */
    val TT = Regex("(\\bTT\\b|time ?trial|parkrun|\\bCPT?\\b|\\brace\\b(?!\\s*-?\\s*pace))", RegexOption.IGNORE_CASE)
    fun isTtName(name: String) = TT.containsMatchIn(name)

    /** [longSeries]: optional multi-year Fitness history (for the calendar view); defaults to the cached 12 months. */
    fun compute(ctx: Context, longSeries: List<Day>? = null): Summary? {
        val s = Prefs.snapshot(ctx) ?: return null
        // Travel phases ([PhaseStreaks]): travel days don't count or break; above the zone in build-in / build-out doesn't break. No trip: no change.
        val phaseOf: (LocalDate) -> TravelPhases.Phase = runCatching { TravelStore.phaseOf(ctx) }.getOrDefault { _: LocalDate -> TravelPhases.Phase.NONE }
        val band = Prefs.fitnessBand(ctx) / 100.0
        val fatMin = Prefs.fatigueMin(ctx) / 100.0
        // Merge long history with the fresh snapshot (snapshot wins on overlapping days)
        val series = if (longSeries == null) s.days.sortedBy { it.date } else
            (longSeries.associateBy { it.date } + s.days.associateBy { it.date }).values.sortedBy { it.date }
        if (series.size < 30) return null
        val races = (Prefs.raceHistory(ctx)?.second.orEmpty().map { RaceRef(LocalDate.parse(it.date), it.category, it.name) } +
            s.races.map { RaceRef(LocalDate.parse(it.date), it.category, it.name) }).distinctBy { it.date }
        val raceDates = races.map { it.date }.toSet()
        // Race build-out ([RacePhases]): after the 3 recovery days, above the zone doesn't break a streak (like travel build-out). Race rules win.
        val racePhaseOf: (LocalDate) -> TravelPhases.Phase? = runCatching { PhaseStore.raceStreakPhase(ctx, races) }.getOrDefault { _: LocalDate -> null }
        // Scheduled / done time trials (not races) → mini-taper windows
        val ttDates = (s.week.filter { isTtName(it.name) }.map { it.date } + s.runs.filter { isTtName(it.name) }.map { it.date } +
            Prefs.ttDates(ctx)?.second.orEmpty())
            .mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }.filter { it !in raceDates }.toSet()

        val byDate = series.associateBy { it.date }
        val idx = series.withIndex().associate { it.value.date to it.index }
        // Peak Fitness over the last [days] days ending at d (walks back from d's index: fast on long histories)
        fun peak(d: LocalDate, days: Long): Double? {
            val i = idx[d.toString()] ?: return null
            val lo = d.minusDays(days).toString()
            var k = i; var m = Double.NEGATIVE_INFINITY
            while (k >= 0 && series[k].date > lo) { if (series[k].ctl > m) m = series[k].ctl; k-- }
            return m.takeIf { it.isFinite() }
        }

        val start = LocalDate.parse(series.first().date).plusDays(60)
        val today = LocalDate.now()
        val dayResults = mutableListOf<DayResult>()
        var d = start
        while (!d.isAfter(today)) {
            val day = byDate[d.toString()]
            if (day == null) { dayResults += DayResult(d, Status.NONE, emptyList()); d = d.plusDays(1); continue }
            val ref = Taper.reference(peak(d, 60), peak(d, 90), peak(d, 120)) ?: day.ctl
            val after = races.firstOrNull { !it.date.isAfter(d) && ChronoUnit.DAYS.between(it.date, d) <= 3 }
            val ahead = races.filter { !it.date.isBefore(d) }.minByOrNull { it.date }
            val taperLen = when (ahead?.category) { "RACE_A" -> 14L; "RACE_B" -> 10L; "RACE_C" -> 5L; else -> 0L }
            val inTaper = ahead != null && ChronoUnit.DAYS.between(d, ahead.date) in 1..taperLen
            val mini = ttDates.any { tt -> ChronoUnit.DAYS.between(d, tt) in -1L..2L }
            val floorOk = day.ctl >= (1 - band) * ref
            val notes = mutableListOf<String>()
            val travelPhase = phaseOf(d)
            val racePhase = racePhaseOf(d).takeIf { travelPhase != TravelPhases.Phase.TRAVEL }
            val phase = RacePhases.dayPhase(travelPhase, racePhase)
            val status = when {
                after != null -> { notes += "Race / recovery (${after.name.take(24)})"; Status.EXEMPT }
                phase == TravelPhases.Phase.TRAVEL -> { notes += TRAVEL_NOTE; Status.EXEMPT }
                inTaper -> {
                    val ok = day.ctl >= 0.88 * ref
                    notes += "Taper for ${ahead!!.name.take(24)}"
                    if (!ok) notes += "Fitness below taper floor"
                    if (ok) Status.TAPER_OK else Status.TAPER_MISS
                }
                mini -> {
                    notes += "TT mini-taper"
                    if (!floorOk) { notes += "Fitness below floor"; Status.RED } else Status.MINI
                }
                else -> {
                    val fatOk = day.atl >= fatMin * day.ctl
                    val formOk = PhaseStreaks.formOk(phase, day.form)
                    // Day streak: 3-day average Form, so a single rest or recovery day doesn't break it
                    val f3 = (idx[d.toString()]!!).let { i -> (maxOf(0, i - 2)..i).map { series[it].form } }.average()
                    val dailyOk = PhaseStreaks.dayOk(phase, floorOk, f3, floorOk && f3 in -15.0..8.0)
                    if (!floorOk) notes += "Fitness below floor"
                    if (floorOk && !dailyOk) notes += "3-day Form ${FormCalc.fmt(f3)} (limit −15${FormCalc.unit} to +8${FormCalc.unit})"
                    if (!fatOk) notes += "Fatigue low"
                    if (!formOk) notes += "Form outside Grey"
                    if (PhaseStreaks.isBuild(phase)) notes += if (racePhase != null) RACE_OUT_NOTE else if (phase == TravelPhases.Phase.BUILD_IN) BUILD_IN_NOTE else BUILD_OUT_NOTE
                    when { !dailyOk -> Status.RED; fatOk && formOk -> Status.GREEN; else -> Status.AMBER }
                }
            }
            dayResults += DayResult(d, status, notes, day, ref)
            d = d.plusDays(1)
        }

        // ---- Planned vs actual load (from the Streaks tab's load index; this week from the snapshot)
        val tolPct = Prefs.planTolerance(ctx)
        val tol = tolPct / 100.0
        val li = Prefs.loadIndex(ctx)
        val actualByDay = (li?.first.orEmpty()).toMutableMap()
        val plannedByDay = (li?.second.orEmpty()).toMutableMap()
        // The cached index holds intervals.icu's week Load on each Monday; the snapshot's week rows are fresher for the recent weeks
        for ((mon, v) in s.weekLoads) {
            val m = runCatching { LocalDate.parse(mon) }.getOrNull() ?: continue
            for (k in 0L..6L) actualByDay.remove(m.plusDays(k).toString())
            actualByDay[mon] = v
        }
        val thisMonday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        if (s.week.isNotEmpty()) for (k in 0L..6L) actualByDay.remove(thisMonday.plusDays(k).toString())
        s.week.groupBy { it.date }.forEach { (dd, ws) ->
            actualByDay[dd] = LoadFactors.sum(ws.filter { it.status == WorkoutStatus.DONE })
            plannedByDay[dd] = LoadFactors.sum(ws) { if (it.status == WorkoutStatus.DONE) it.plannedLoad else it.load }
        }
        fun loads(from: LocalDate, to: LocalDate): Pair<Int?, Int?> {
            if (li == null && from.isBefore(today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)))) return null to null
            var p = 0; var a = 0; var dd = from
            while (!dd.isAfter(to)) { p += plannedByDay[dd.toString()] ?: 0; a += actualByDay[dd.toString()] ?: 0; dd = dd.plusDays(1) }
            return p to a
        }

        // ---- Weeks
        val weeks = dayResults.groupBy { it.date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) }.toSortedMap().map { (mon, ds) ->
            val complete = mon.plusDays(6).isBefore(today)
            val withData = ds.filter { it.day != null }
            val normal = withData.filter { it.status == Status.GREEN || it.status == Status.AMBER || it.status == Status.RED }
            val taperish = withData.count { it.status == Status.TAPER_OK || it.status == Status.TAPER_MISS || it.status == Status.EXEMPT }
            val travelDays = withData.count { TRAVEL_NOTE in it.notes }
            val buildWeek = ds.any { BUILD_IN_NOTE in it.notes || BUILD_OUT_NOTE in it.notes || RACE_OUT_NOTE in it.notes }
            val exit = withData.lastOrNull()
            val reasons = mutableListOf<String>()
            val green = ds.count { it.status == Status.GREEN }
            if (exit == null) return@map WeekResult(mon, ds, null, green, complete, null, null, null, null, null, "no data", emptyList())
            val exitDay = exit.day!!; val ref = exit.ref ?: exitDay.ctl
            // a week that is mostly travel doesn't count and doesn't break the streak
            if (taperish >= 4 && travelDays * 2 >= taperish) {
                return@map WeekResult(mon, ds, null, green, complete, null, null, exitDay.ctl, exitDay.form, null, WeekOutlook.TRAVEL_KIND,
                    listOf("Travel week: doesn't count, doesn't break the streak"))
            }
            if (taperish >= 4) {
                if (withData.any { it.status == Status.TAPER_MISS }) reasons += "Fitness dipped below the race floor (noted, not counted)"
                return@map WeekResult(mon, ds, true, green, complete, null, null, exitDay.ctl, exitDay.form, 0.88 * ref, "taper / race week", reasons)
            }
            val floor = (1 - band) * ref
            val avgForm = normal.mapNotNull { it.day?.form }.takeIf { it.isNotEmpty() }?.average()
            val avgCtl = normal.mapNotNull { it.day?.ctl }.takeIf { it.isNotEmpty() }?.average()
            val avgAtl = normal.mapNotNull { it.day?.atl }.takeIf { it.isNotEmpty() }?.average()
            val ratio = if (avgCtl != null && avgAtl != null && avgCtl > 0) avgAtl / avgCtl else null
            val exitFloorOk = exitDay.ctl >= floor
            // Exit Form must be in Grey too, unless the week ends in a TT mini-taper / race window
            val exitNormal = exit.status == Status.GREEN || exit.status == Status.AMBER || exit.status == Status.RED
            val exitFormOk = !exitNormal || exitDay.form in -10.0..5.0 || (buildWeek && exitDay.form < -10.0)
            val u = FormCalc.unit
            val rec = recoveryRace(races, mon, mon.plusDays(6))
            val second = if (rec == null) secondWeekRace(races, mon, mon.plusDays(6)) else null
            val relaxed = second != null
            val formHi = if (relaxed) RELAXED_FORM_MAX else 5.0
            val ratioMin = if (relaxed) RELAXED_FATIGUE_MIN else fatMin
            if (!exitFloorOk) reasons += "Exited with Fitness ${exitDay.ctl.toInt()} (floor ${floor.toInt()})"
            if (!exitFormOk) reasons += "Exited with Form ${FormCalc.fmt(exitDay.form)} (Grey zone is −10$u to +5$u)"
            var passed = exitFloorOk && exitFormOk
            var borderline = false
            if (normal.size >= 3) {
                if (avgForm != null && avgForm !in -10.0..formHi && !(buildWeek && avgForm < -10.0)) {
                    passed = false
                    reasons += if (relaxed) "Average Form ${FormCalc.fmt(avgForm)} (limit −10$u to +${formHi.toInt()}$u in the 2nd week)"
                        else "Average Form ${FormCalc.fmt(avgForm)} (Grey zone is −10$u to +5$u)"
                }
                if (ratio != null && ratio < ratioMin) {
                    passed = false
                    reasons += "Average Fatigue ${(ratio * 100).toInt()}% of Fitness (needs at least ${(ratioMin * 100).roundToInt()}%)"
                }
            }
            if (relaxed) {
                // Building after the race: Sunday's Fitness must be above the Sunday before
                val prev = byDate[mon.minusDays(1).toString()]?.ctl
                if (prev != null && exitDay.ctl <= prev) {
                    passed = false
                    reasons += "Fitness must rise in the 2nd week: ${String.format(java.util.Locale.US, "%.1f", exitDay.ctl)} vs ${String.format(java.util.Locale.US, "%.1f", prev)} the Sunday before"
                }
                if (passed && normal.size >= 3) {
                    val parts = listOfNotNull(
                        avgForm?.takeIf { it >= formHi - BORDERLINE_MARGIN }?.let { "Form ${FormCalc.fmt(it)} (limit ${FormCalc.fmt(formHi)})" },
                        avgForm?.takeIf { it <= -10.0 + BORDERLINE_MARGIN }?.let { "Form ${FormCalc.fmt(it)} (limit ${FormCalc.fmt(-10.0)})" },
                        ratio?.takeIf { it * 100 <= ratioMin * 100 + BORDERLINE_MARGIN }?.let { "Fatigue ${(it * 100).roundToInt()}% (limit ${(ratioMin * 100).roundToInt()}%)" },
                    )
                    if (parts.isNotEmpty()) { borderline = true; reasons += parts.joinToString(" · ") }
                }
                reasons.add(0, "Relaxed limits: Form −10$u to +${formHi.toInt()}$u, Fatigue at least ${(ratioMin * 100).roundToInt()}% of Fitness, Fitness rising")
            }
            var kind = if (relaxed) "2nd week after ${second!!.name.take(30)} (relaxed)" else if (ds.any { it.status == Status.MINI }) "TT mini-taper week" else "build week"
            if (buildWeek && !relaxed) {
                kind = WeekOutlook.BUILD_KIND
                reasons.add(0, "Build-in / build-out: above the zone doesn't break the streak; below it does")
            }
            // Plan adherence: a week run as planned counts, even if Form was deliberately below Grey (a build block)
            val (pl, ac) = loads(mon, minOf(mon.plusDays(6), today))
            if (!passed && tol > 0 && pl != null && ac != null && pl >= 50 && Charts.planMark(ac, pl, tolPct) == 0 &&
                exitFloorOk && (avgForm == null || avgForm >= -30)) {
                passed = true
                kind = "on-plan build week"
                reasons.add(0, "Passed on plan: load ${ac} vs ${pl} planned")
            }
            // A week inside the recovery window after a race that fails doesn't count and doesn't break the streak
            if (rec != null && !passed) {
                val label = "Recovery week after ${rec.name.take(30)}"
                return@map WeekResult(mon, ds, null, green, complete, avgForm, ratio, exitDay.ctl, exitDay.form, floor, label,
                    listOf("$label: doesn't count, doesn't break the streak") + reasons, pl, ac, rec.name)
            }
            WeekResult(mon, ds, passed, green, complete, avgForm, ratio, exitDay.ctl, exitDay.form, floor, kind, reasons, pl, ac, rec?.name,
                relaxed = relaxed && kind.startsWith("2nd week"), borderline = borderline && passed && kind.startsWith("2nd week"))
        }
        val done = weeks.filter { it.complete }
        fun streak(list: List<Boolean?>): Int { var n = 0; for (p in list.reversed()) { if (p == null) continue; if (p) n++ else break }; return n }
        var best = 0; var run = 0
        for (w in done) { if (w.passed == true) { run++; best = maxOf(best, run) } else if (w.passed == false) run = 0 }

        // ---- Months (weeks assigned by their Monday)
        val months = weeks.groupBy { it.monday.withDayOfMonth(1) }.toSortedMap().map { (m, ws) ->
            val mDays = dayResults.filter { it.date.withDayOfMonth(1) == m && it.day != null }
            val normalForms = mDays.filter { it.status == Status.GREEN || it.status == Status.AMBER || it.status == Status.RED }.mapNotNull { it.day?.form }
            val avgForm = normalForms.takeIf { it.isNotEmpty() }?.average()
            val entry = mDays.firstOrNull()?.day?.ctl; val exit = mDays.lastOrNull()?.day?.ctl
            val hadRace = races.any { it.date.withDayOfMonth(1) == m }
            val failed = ws.count { it.complete && it.passed == false }
            val complete = m.plusMonths(1).minusDays(1).isBefore(today)
            val (mp, ma) = loads(m, minOf(m.plusMonths(1).minusDays(1), today))
            val onPlan = tol > 0 && mp != null && ma != null && mp >= 200 && Charts.planMark(ma, mp, tolPct) == 0
            // A month run on plan may sit deliberately below Grey (build); it still mustn't hit the high-risk zone
            val formOk = avgForm == null || avgForm in -12.0..5.0 || (onPlan && avgForm >= -30)
            val passed = if (!complete || entry == null || exit == null) null else
                failed <= 1 && exit >= entry * (if (hadRace) 0.90 else 0.97) && formOk
            MonthResult(m, ws, passed, avgForm, entry, exit, failed, hadRace, onPlan)
        }
        // Day streak (consecutive passing days up to the latest day with data)
        // Taper / race / recovery days always count as passed
        fun dayPass(r: DayResult): Boolean? = when (r.status) {
            Status.EXEMPT -> if (TRAVEL_NOTE in r.notes) null else true
            Status.TAPER_OK, Status.TAPER_MISS -> true
            Status.RED -> false
            else -> true
        }
        val judgedDays = dayResults.filter { it.status != Status.NONE }
        var dStreak = 0
        for (r in judgedDays.reversed()) { val p = dayPass(r) ?: continue; if (p) dStreak++ else break }
        var bestD = 0; var runD = 0
        for (r in judgedDays) { when (dayPass(r)) { true -> { runD++; bestD = maxOf(bestD, runD) }; false -> runD = 0; null -> Unit } }
        val dayRuns = runs(judgedDays, { it.date }, { it.date }, { dayPass(it) }, { it.notes.firstOrNull { n -> !n.startsWith("Fatigue") && !n.startsWith("Form outside") } ?: "missed the day rules" })
        val weekRuns = runs(done, { it.monday }, { it.monday.plusDays(6) }, { it.passed }, { it.reasons.joinToString(" · ").ifBlank { "missed" } })
        val monthRuns = runs(months.filter { it.passed != null }, { it.month }, { it.month.plusMonths(1).minusDays(1) }, { it.passed }, { m ->
            listOfNotNull(
                if (m.failedWeeks > 1) "${m.failedWeeks} weeks failed" else null,
                if (m.entryCtl != null && m.exitCtl != null && m.exitCtl < m.entryCtl * (if (m.hadRace) 0.9 else 0.97)) "Fitness fell ${((1 - m.exitCtl / m.entryCtl) * 100).toInt()}%" else null,
                m.avgForm?.takeIf { it !in -12.0..5.0 }?.let { "avg Form ${FormCalc.fmt(it)} (limit −12${FormCalc.unit} to +5${FormCalc.unit})" },
            ).joinToString(" · ").ifBlank { "missed" }
        })
        return Summary(dayResults, weeks, months, streak(done.map { it.passed }), streak(months.map { it.passed }), best,
            weeks.lastOrNull()?.takeIf { !it.complete }, dStreak, bestD, dayRuns, weekRuns, monthRuns)
    }
}
