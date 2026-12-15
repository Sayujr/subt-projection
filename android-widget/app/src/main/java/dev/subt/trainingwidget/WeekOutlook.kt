package dev.subt.trainingwidget

import android.content.Context
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/**
 * Will this week pass the load-balance streak, and if not, the smallest change that saves it.
 * Plays the rest of the week forward with the planned loads (CTL τ 42, ATL τ 7) and judges the result with the
 * same week rules as [Streaks]: average Form in Grey (−10..+5), average Fatigue ≥ fatigueMin × Fitness,
 * exit Fitness ≥ floor, exit Form in Grey, or the week run on plan (load within tolerance).
 */
object WeekOutlook {
    enum class State { ON_TRACK, AT_RISK, LOST, RECOVERY }

    /** One remaining day: its date, planned load still to do, and whether it holds the long run or a race (no add-ons there). */
    /** [plannedLoad] is the day's own load; [fitLoad] is what it puts into Fitness and the week Load (intervals.icu's per-sport factors). */
    data class Left(val date: LocalDate, val plannedLoad: Double, val noAdd: Boolean, val plannedEventLoads: List<Double> = emptyList(), val race: Boolean = false,
                    val fitLoad: Double = plannedLoad)

    /** A walk or hike the fix adds on [date] (load [WALK_PER_MIN] / [HIKE_PER_MIN] per minute). */
    data class Add(val date: LocalDate, val minutes: Int, val hike: Boolean)
    data class Fix(val text: String, val addDate: LocalDate? = null, val addMinutes: Int = 0, val adds: List<Add> = emptyList())
    data class Result(val state: State, val why: String?, val fix: Fix?, val projForm: Double?)

    /** [formHi] / [mustExceedCtl]: the 2nd week after an A race (Form up to +12, Fitness above last Sunday's), else Grey's +5 and no rise needed. */
    /** [aboveOk]: a travel build-in / build-out week, where going above the zone (Form below −10) doesn't fail it ([PhaseStreaks]). */
    data class Rules(val floor: Double, val fatMin: Double, val tolPct: Int, val formHi: Double = 5.0, val mustExceedCtl: Double? = null, val aboveOk: Boolean = false)

    /** The rules this week is judged on, the relaxed ones when it is the 2nd week after an A race (the same as [Streaks]). */
    fun rulesFor(ctx: Context, tw: Streaks.WeekResult?, s: Snapshot): Rules {
        val tol = Prefs.planTolerance(ctx)
        val floor = tw?.floor ?: 0.0
        if (tw == null || !tw.relaxed) return Rules(floor, Prefs.fatigueMin(ctx) / 100.0, tol, aboveOk = tw?.kind == BUILD_KIND)
        return Rules(floor, Streaks.RELAXED_FATIGUE_MIN, tol, Streaks.RELAXED_FORM_MAX, s.days.firstOrNull { it.date == tw.monday.minusDays(1).toString() }?.ctl)
    }

    /** [Streaks] week kinds of the travel phases. */
    const val TRAVEL_KIND = "Travel week"
    const val BUILD_KIND = "travel build-in / build-out week"

    const val WALK_PER_MIN = 0.3
    const val HIKE_PER_MIN = 0.5
    private val WALK_MINUTES = listOf(30, 45, 60, 75, 90, 120, 150, 180)
    private val COMBO_MINUTES = listOf(45, 60, 90, 120)
    fun rateOf(hike: Boolean) = if (hike) HIKE_PER_MIN else WALK_PER_MIN

    private val KC = LoadModel.K_FITNESS
    private val KA = LoadModel.K_FATIGUE

    /**
     * [done]: this week's days with data so far (Monday on), [startCtl]/[startAtl]: values at the end of the last day in
     * [done] (or the Sunday before when empty), [left]: the remaining days in order, [weekPlanned]/[weekDone]: loads for
     * the plan-adherence pass, [easyLoadPerMin]: load of one easy minute.
     */
    fun judge(done: List<Day>, startCtl: Double, startAtl: Double, left: List<Left>, weekPlanned: Int, weekDone: Int,
              rules: Rules, easyLoadPerMin: Double, fatigueAdjust: Map<LocalDate, Double> = emptyMap()): Result? {
        if (left.isEmpty()) return null
        // [extra]: added load by date, of [extraType] (its Fitness / Fatigue factors apply); [scale]: share of a day's planned load kept
        fun play(extra: Map<LocalDate, Double>, scale: Map<LocalDate, Double> = emptyMap(), extraType: (LocalDate) -> String = { "Run" }): Triple<List<Pair<Double, Double>>, Int, Pair<Double, Double>> {
            var c = startCtl; var a = startAtl
            val out = done.map { it.ctl to it.atl }.toMutableList()
            var load = weekDone
            for (l in left) {
                val k = scale[l.date] ?: 1.0
                val x = extra[l.date] ?: 0.0
                val ld = l.fitLoad * k + LoadFactors.fit(extraType(l.date), x)
                val xFat = LoadFactors.fat(extraType(l.date), x) - LoadFactors.fit(extraType(l.date), x)
                // intervals.icu feeds Fatigue a slightly different load than Fitness: the plan line's own difference ([WhatIf.atlAdjust])
                c += (ld - c) * KC; a += ((ld + (fatigueAdjust[l.date] ?: 0.0) * k + xFat).coerceAtLeast(0.0) - a) * KA
                out += c to a
                load += ld.toInt()
            }
            return Triple(out, load, c to a)
        }
        fun verdict(days: List<Pair<Double, Double>>, load: Int, exit: Pair<Double, Double>): String? {
            val forms = days.map { FormCalc.of(it.first, it.second) }
            val avgForm = forms.average()
            val ratio = days.map { it.second }.average() / days.map { it.first }.average().coerceAtLeast(1e-6)
            val exitForm = FormCalc.of(exit.first, exit.second)
            if (exit.first < rules.floor) return "Fitness would end at ${exit.first.toInt()}, below ${rules.floor.toInt()}"
            val onPlan = weekPlanned >= 50 && Charts.planMark(load, weekPlanned, rules.tolPct) == 0 && avgForm >= -30
            if (onPlan) return null
            if (exitForm !in -10.0..5.0 && !(rules.aboveOk && exitForm < -10.0)) return "Form would end at ${exitForm.toInt()}${FormCalc.unit}" + if (exitForm > 5) ": too fresh" else ": too tired"
            if (days.size >= 3 && avgForm !in -10.0..rules.formHi && !(rules.aboveOk && avgForm < -10.0)) return "Form would average ${avgForm.toInt()}${FormCalc.unit}" + if (avgForm > rules.formHi) ": too fresh" else ": too tired"
            if (rules.mustExceedCtl != null && exit.first <= rules.mustExceedCtl) return "Fitness would end at ${exit.first.toInt()}, not above last Sunday's ${rules.mustExceedCtl.toInt()}"
            if (days.size >= 3 && ratio < rules.fatMin) return "Fatigue would average ${(ratio * 100).toInt()}% of Fitness: too little load"
            return null
        }
        val base = play(emptyMap())
        val why = verdict(base.first, base.second, base.third)
        val projForm = FormCalc.of(base.third.first, base.third.second)
        if (why == null) return Result(State.ON_TRACK, null, Fix("Do the rest of the week as planned"), projForm)

        val tooTired = why.contains("too tired")
        if (!tooTired) {
            // Add easy minutes: smallest amount that passes, earliest day on ties; never on the long-run or race day
            val mins = listOf(20, 30, 40, 50, 60, 75, 90)
            for (m in mins) for (l in left.filter { !it.noAdd }) {
                val r = play(mapOf(l.date to m * easyLoadPerMin))
                if (verdict(r.first, r.second, r.third) == null) {
                    val f = FormCalc.of(r.third.first, r.third.second)
                    return Result(State.AT_RISK, why, Fix("Add $m min easy ${dayName(l.date)} → Form ${f.toInt()}${FormCalc.unit} ✓", l.date, m), projForm)
                }
            }
            // Running can't fix it (the rest of the week is the long run or a race): a walk, then a hike, then both, on any
            // remaining day including the long-run day (not race day)
            val days = left.filter { !it.race }
            for (hike in listOf(false, true)) for (m in WALK_MINUTES) for (l in days) {
                val r = play(mapOf(l.date to m * rateOf(hike)), extraType = { if (hike) "Hike" else "Walk" })
                if (verdict(r.first, r.second, r.third) == null) {
                    val f = FormCalc.of(r.third.first, r.third.second)
                    return Result(State.AT_RISK, why, Fix("${if (hike) "Hike" else "Walk"} $m min ${dayName(l.date)} → Form ${f.toInt()}${FormCalc.unit} ✓", l.date, m, listOf(Add(l.date, m, hike))), projForm)
                }
            }
            for (mw in COMBO_MINUTES) for (mh in COMBO_MINUTES) for (a in days) for (b in days) {
                if (a.date == b.date) continue
                val r = play(mapOf(a.date to mw * WALK_PER_MIN, b.date to mh * HIKE_PER_MIN), extraType = { if (it == a.date) "Walk" else "Hike" })
                if (verdict(r.first, r.second, r.third) == null) {
                    val f = FormCalc.of(r.third.first, r.third.second)
                    return Result(State.AT_RISK, why, Fix("Walk $mw min ${dayName(a.date)} + hike $mh min ${dayName(b.date)} → Form ${f.toInt()}${FormCalc.unit} ✓", a.date, mw,
                        listOf(Add(a.date, mw, false), Add(b.date, mh, true))), projForm)
                }
            }
        } else {
            // Ease off: make one remaining day easy (60 % of its load), then rest it (0), earliest that passes
            for (s in listOf(0.6, 0.0)) for (l in left.filter { it.plannedLoad > 0 && !it.noAdd }) {
                val r = play(emptyMap(), mapOf(l.date to s))
                if (verdict(r.first, r.second, r.third) == null) {
                    val f = FormCalc.of(r.third.first, r.third.second)
                    val what = if (s == 0.0) "Rest ${dayName(l.date)}" else "Keep ${dayName(l.date)} easy"
                    return Result(State.AT_RISK, why, Fix("$what → Form ${f.toInt()}${FormCalc.unit} ✓"), projForm)
                }
            }
        }
        return Result(State.LOST, why, null, projForm)
    }

    /** "Week at risk" is sent only while the Week card itself would say at risk (never On track, Recovery or Lost-without-a-fix noise). */
    fun shouldNotify(res: Result?): Boolean = res != null && res.state == State.AT_RISK

    /** The streak is not in danger this week: the card says On track or Recovery. */
    fun streakSafe(res: Result?): Boolean = res != null && (res.state == State.ON_TRACK || res.state == State.RECOVERY)

    private fun dayName(d: LocalDate) = if (d == LocalDate.now()) "today" else d.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault())

    /** A week in the recovery window after a race can't break the streak: no "at risk" / "won't pass", just "Recovery week · streak safe". */
    fun applyRecovery(res: Result?, recoveryAfter: String?): Result? =
        if (res != null && res.state != State.ON_TRACK && recoveryAfter != null)
            Result(State.RECOVERY, "Recovery week after $recoveryAfter", Fix("This week doesn't count and doesn't break the streak"), res.projForm)
        else res

    /** Builds the inputs from the snapshot and judges this week. Null when there's nothing to judge (taper weeks, no data). */
    fun compute(ctx: Context, st: Streaks.Summary, loadOverride: Map<LocalDate, Double>? = null): Result? {
        val s = Prefs.snapshot(ctx) ?: return null
        val tw = st.thisWeek ?: return null
        if (tw.kind.contains("taper") && !tw.kind.startsWith("Recovery")) return null
        if (tw.kind == TRAVEL_KIND) return Result(State.RECOVERY, "Travel week", Fix("Travel days don't count and don't break the streak"), null)
        val floor = tw.floor ?: return null
        val today = LocalDate.now()
        val mon = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val sun = mon.plusDays(6)
        val byDate = s.days.associateBy { it.date }
        val evening = java.time.LocalTime.now().hour >= 20
        // Today is still open when something is planned and not done, unless it's late evening
        val todayOpen = !evening && s.week.any { it.date == today.toString() && it.status == WorkoutStatus.PLANNED }
        val lastDone = if (todayOpen) today.minusDays(1) else today
        val done = generateSequence(mon) { it.plusDays(1) }.takeWhile { !it.isAfter(lastDone) }.mapNotNull { byDate[it.toString()] }.toList()
        val start = byDate[lastDone.toString()] ?: s.days.filter { it.date <= lastDone.toString() }.maxByOrNull { it.date } ?: return null
        val left = generateSequence(lastDone.plusDays(1)) { it.plusDays(1) }.takeWhile { !it.isAfter(sun) }.map { d ->
            val items = s.week.filter { it.date == d.toString() && it.status != WorkoutStatus.DONE }
            val long = items.any { it.type.contains("Run", true) && it.seconds >= 75 * 60 }
            val race = items.any { it.status == WorkoutStatus.RACE }
            val o = loadOverride?.get(d)
            Left(d, o ?: items.sumOf { it.load }.toDouble(), long || race, race = race, fitLoad = o ?: items.sumOf { LoadFactors.fit(it) })
        }.toList()
        // intervals.icu's week Load: each session × its sport's Fitness factor ([LoadFactors])
        val weekDone = LoadFactors.sum(s.week.filter { it.status == WorkoutStatus.DONE })
        val weekPlanned = LoadFactors.sum(s.week) { if (it.status == WorkoutStatus.DONE) maxOf(it.plannedLoad, it.load) else it.load }
        // Easy-minute load from this week's done easy runs, else a typical 0.75 per minute
        val easy = s.week.filter { it.status == WorkoutStatus.DONE && it.type.contains("Run", true) && it.name.contains("easy", true) && it.seconds > 0 }
        val perMin = easy.takeIf { it.isNotEmpty() }?.let { e -> e.sumOf { it.load }.toDouble() / (e.sumOf { it.seconds } / 60.0) } ?: 0.75
        val res = judge(done, start.ctl, start.atl, left, weekPlanned, weekDone,
            rulesFor(ctx, tw, s).copy(floor = floor), perMin, WhatIf.atlAdjust(s, today))
        return applyRecovery(res, tw.recoveryAfter)
    }
}
