package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * The newer widget parts' pure rules (no Android), tested in PlanMoreTest: the risk line's "→ Y% if you start by HH:MM", the last 14 days
 * as dots and the hours your runs start, the pre-race positive-only gating, the week strip, the trip strip, the steps pace and walk nudge,
 * and which content the auto-swap widget shows. Every number comes from intervals.icu (planned and done sessions, Form) or your own run
 * history; nothing here works out load or Form. Rendering is in [PlanWidgets].
 */
object PlanMore {

    // ---------------------------------------------------------------- 1 · "Risk X% → Y% if you start by HH:MM"

    /** [x]: the risk if you leave the run to the start-by time; [y]: the risk at the earlier hour [atMin] (minutes after midnight). */
    data class Earlier(val x: PlanCalc.Risk, val atMin: Int, val y: PlanCalc.Risk)

    /**
     * The same history rule as [PlanCalc.risk], evaluated at the start-by time ([x]) and at the full hours before it that are still ahead
     * of now (the latest first); the first earlier hour whose risk is lower (as a whole percent) is returned. Null when there is no such
     * hour (start-by is within the hour, it has passed, or starting earlier doesn't lower the risk in your history).
     */
    fun earlierStart(history: List<PlanCalc.DayRec>, today: LocalDate, nowMin: Int, startBy: Int, onlyFallbackLeft: Boolean = false): Earlier? {
        if (startBy <= nowMin) return null
        val x = PlanCalc.risk(history, today, startBy, onlyFallbackLeft) ?: return null
        var h = (startBy / 60) * 60 - 60
        while (h >= nowMin) {
            val y = PlanCalc.risk(history, today, h, onlyFallbackLeft)
            if (y != null && y.pct < x.pct) return Earlier(x, h, y)
            h -= 60
        }
        return null
    }

    /** "Risk 18% → 9% if you start by 16:00". */
    fun earlierLine(e: Earlier): String = "Risk ${e.x.pct}% → ${e.y.pct}% if you start by ${PlanCalc.hhmm(e.atMin)}"

    /** D's bottom line: "Start by 16:00 → 9% · streak 12 d" (or "Start by 16:50 · streak 12 d" without a lower hour). */
    fun startLine(e: Earlier?, startBy: Int?, streak: Int?): String? {
        val st = streak?.takeIf { it > 0 }?.let { "streak $it d" }
        val first = when {
            e != null -> "Start by ${PlanCalc.hhmm(e.atMin)} → ${e.y.pct}%"
            startBy != null -> "Start by ${PlanCalc.hhmm(startBy)}"
            else -> null
        }
        return listOfNotNull(first, st).joinToString(" · ").ifBlank { null }
    }

    // ---------------------------------------------------------------- 2 · last 14 days as dots, and the hours your runs start

    enum class Dot { RAN, MISSED, FREE, TODAY }

    /**
     * The last [n] days ending today (oldest first): ran (a run started that day), missed (a run was planned, none done), free (nothing
     * planned and no run, or not read yet), today hollow.
     */
    fun lastDays(history: List<PlanCalc.DayRec>, today: LocalDate, n: Int = 14): List<Pair<LocalDate, Dot>> {
        val by = history.groupBy { it.date }
        return (n - 1 downTo 0).map { k ->
            val d = today.minusDays(k.toLong())
            val recs = by[d].orEmpty()
            d to when {
                k == 0 -> Dot.TODAY
                recs.any { it.firstRunMin != null } -> Dot.RAN
                recs.any { it.planned } -> Dot.MISSED
                else -> Dot.FREE
            }
        }
    }

    /** How many first runs of the day started in each hour (0..23), over the stored history (planned days and other run days). */
    fun startHours(history: List<PlanCalc.DayRec>): IntArray {
        val a = IntArray(24)
        history.distinctBy { it.date }.forEach { r -> r.firstRunMin?.let { a[(it / 60).coerceIn(0, 23)]++ } }
        return a
    }

    /** "mostly 06–08 · 17–19": up to two runs of neighbouring hours holding at least half the busiest hour's count, biggest first. */
    fun peakText(hours: IntArray): String? {
        val max = hours.maxOrNull() ?: return null
        if (max <= 0) return null
        val on = (0..23).filter { hours[it] * 2 >= max }
        val groups = ArrayList<IntRange>()
        for (h in on) {
            val last = groups.lastOrNull()
            if (last != null && last.last == h - 1) groups[groups.size - 1] = last.first..h else groups += h..h
        }
        val top = groups.sortedByDescending { g -> g.sumOf { hours[it] } }.take(2).sortedBy { it.first }
        return "mostly " + top.joinToString(" · ") { g -> String.format(Locale.US, "%02d–%02d", g.first, g.last + 1) }
    }

    // ---------------------------------------------------------------- 5 · pre-race: positive-only on every widget

    /** From [PhaseNotify.POSITIVE_ONLY_DAYS] days before an A / B / C race through race day: risk and anything red hide. */
    fun positiveOnly(daysToRace: Int?): Boolean = !PlanCalc.showRisk(daysToRace)

    /** The same from the race profile the rest of the app uses. */
    fun positiveOnly(p: PhaseNotify.Profile): Boolean = !PlanCalc.showRisk(p)

    /**
     * "Taper on track ✓" only when it is true: the taper check the app already makes (race-morning Fatigue, projected from intervals.icu's
     * Fitness / Fatigue and the planned sessions, not above the top of the taper range [fatHi], the same rule as the taper notice) and
     * today's Form as intervals.icu gives it in the grey or fresh zone. Anything unknown: false (the widget then shows just the plan).
     */
    fun taperOnTrack(eveAtl: Double?, fatHi: Double?, formToday: Double?): Boolean {
        if (eveAtl == null || fatHi == null || formToday == null) return false
        val z = FormZone.of(formToday)
        return eveAtl <= fatHi && (z == FormZone.GREY || z == FormZone.FRESH)
    }

    /** "Race in 3 days" / "Race tomorrow" / "Race day". */
    fun raceIn(days: Int): String = when {
        days <= 0 -> "Race day"
        days == 1 -> "Race tomorrow"
        else -> "Race in $days days"
    }

    /** "RACE_B" → "B race". */
    fun raceCat(category: String): String = category.removePrefix("RACE_").takeIf { it.length == 1 }?.let { "$it race" } ?: "race"

    // ---------------------------------------------------------------- 4 · week strip (Mon–Sun, planned vs done)

    enum class WeekState { DONE, MISSED, TODO, AHEAD, REST, RACE }

    /** One day: [label] is the minutes (done, else planned), "LR" for a long run, "Race" or "—". */
    data class WeekDay(val date: LocalDate, val state: WeekState, val label: String, val today: Boolean)

    private fun isRun(w: Workout) = w.type.contains("Run", ignoreCase = true)

    /**
     * Mon–Sun runs from intervals.icu's own events and activities ([Snapshot.week]: a planned event is DONE once an activity is paired with
     * it; unpaired activities are DONE too). Done: any run done that day (its minutes); planned and not done: missed before today, to do
     * today, ahead after; a race event: Race; nothing: rest. "LR" when a planned run (or the planned event a done run was paired with) is
     * at least [longMin] minutes. Only minutes intervals.icu has are shown; no load is worked out.
     */
    fun weekStrip(week: List<Workout>, today: LocalDate, longMin: Int = TravelPlan.LONG_MIN): List<WeekDay> {
        val monday = today.with(java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        return (0..6).map { i ->
            val d = monday.plusDays(i.toLong())
            val ds = d.toString()
            val day = week.filter { it.date == ds }
            val runs = day.filter { isRun(it) }
            val done = runs.filter { it.status == WorkoutStatus.DONE }
            val planned = runs.filter { it.status == WorkoutStatus.PLANNED }
            val race = day.any { it.status == WorkoutStatus.RACE }
            val plannedMin = (planned.sumOf { maxOf(it.plannedSeconds, it.seconds) } + 30) / 60
            val doneMin = (done.sumOf { it.seconds } + 30) / 60
            val long = (planned + done).any { it.plannedSeconds >= longMin * 60 } || planned.any { it.seconds >= longMin * 60 }
            val state = when {
                race && done.isEmpty() -> WeekState.RACE
                done.isNotEmpty() -> WeekState.DONE
                planned.isNotEmpty() && d.isBefore(today) -> WeekState.MISSED
                planned.isNotEmpty() && d == today -> WeekState.TODO
                planned.isNotEmpty() -> WeekState.AHEAD
                else -> WeekState.REST
            }
            val label = when (state) {
                WeekState.RACE -> "Race"
                WeekState.REST -> "—"
                WeekState.DONE -> if (long) "LR" else "$doneMin"
                else -> if (long) "LR" else "$plannedMin"
            }
            WeekDay(d, state, label, d == today)
        }
    }

    /** The day letter: M T W T F S S. */
    fun letter(d: LocalDate): String = d.dayOfWeek.getDisplayName(TextStyle.NARROW, Locale.US)

    // ---------------------------------------------------------------- 8 · trip strip

    enum class TripDay { DONE, TODAY, AHEAD }

    /** One stop on the strip: its short name and its days. */
    data class StripStop(val label: String, val days: List<Pair<LocalDate, TripDay>>)

    /** The trip as stops with day dots; [day] today's day of the trip (null outside it); [nextMove] the next move day after today. */
    data class TripStrip(val stops: List<StripStop>, val day: Int?, val total: Int, val nextMove: LocalDate?, val moveText: String?)

    /** Each trip day goes to the stop you end it at ([Travel.Trip.stopOn]); neighbouring days at the same stop are one group. */
    fun tripStrip(trip: Travel.Trip, today: LocalDate): TripStrip {
        val groups = ArrayList<Pair<Travel.Stop?, MutableList<Pair<LocalDate, TripDay>>>>()
        var d = trip.start
        while (!d.isAfter(trip.end)) {
            val s = trip.stopOn(d)
            val st = when { d.isBefore(today) -> TripDay.DONE; d == today -> TripDay.TODAY; else -> TripDay.AHEAD }
            val last = groups.lastOrNull()
            if (last != null && last.first === s) last.second += d to st else groups += s to mutableListOf(d to st)
            d = d.plusDays(1)
        }
        val stops = groups.map { (s, days) -> StripStop(s?.city?.let { Travel.splitCity(it).first } ?: "", days) }
        val day = if (!today.isBefore(trip.start) && !today.isAfter(trip.end)) (ChronoUnit.DAYS.between(trip.start, today) + 1).toInt() else null
        val next = generateSequence(today.plusDays(1)) { it.plusDays(1) }.takeWhile { !it.isAfter(trip.end) }.firstOrNull { trip.isMoveDay(it) }
        val moveText = next?.let { m ->
            val s = trip.moveDest(m)
            val dm = Travel.minuteOf(s?.depart); val am = Travel.minuteOf(s?.arrive)
            val how = if (s?.kind == Travel.Kind.FLIGHT) "flight" else "drive"
            if (dm != null && am != null && am > dm) "$how ${Fmt.dur(am - dm)}" else null
        }
        return TripStrip(stops, day, trip.days, next, moveText)
    }

    /** "today: day 3 · next move Sat (drive 5h40)" / "today: day 8 of 9 · no more moves". */
    fun tripLine(s: TripStrip): String? {
        val day = s.day ?: return null
        val next = s.nextMove?.let { m ->
            "next move ${m.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)}" + (s.moveText?.let { " ($it)" } ?: "")
        } ?: "no more moves"
        return "today: day $day of ${s.total} · $next"
    }

    /** A stop's name on the strip: whole when it fits [maxChars], else its first three letters in capitals. */
    fun stopLabel(name: String, maxChars: Int): String = if (name.length <= maxChars) name else name.take(3).uppercase(Locale.US)

    // ---------------------------------------------------------------- 7 · steps: pace and the walk nudge

    /** Walking cadence used to turn steps behind into minutes (an easy walk, so the minutes are never too few). */
    const val WALK_SPM = 100

    /**
     * [expected]: where a straight line from 0 at 07:00 to [target] at 21:00 is now; [behind]: how far today's count is under it (0 when on
     * or ahead of it); [walkMin]: minutes of walking now that close the gap (rounded up to 5; null when not behind by at least 300 steps);
     * [perHour]: the steps per hour still needed to reach [target] by 21:00 (null when met or the day is over).
     */
    data class StepsPace(val expected: Int, val behind: Int, val walkMin: Int?, val perHour: Int?)

    fun stepsPace(steps: Int, target: Int, nowMin: Int, fromMin: Int = PlanCalc.WAKE_MIN, endMin: Int = PlanCalc.LATE_MIN): StepsPace {
        val f = ((nowMin - fromMin).toDouble() / (endMin - fromMin)).coerceIn(0.0, 1.0)
        val expected = (target * f).roundToInt()
        val behind = (expected - steps).coerceAtLeast(0)
        val walk = if (behind >= 300 && steps < target) (ceil(behind.toDouble() / WALK_SPM / 5.0) * 5).toInt() else null
        return StepsPace(expected, behind, walk, PlanCalc.stepsPerHour(steps, target, nowMin, endMin))
    }

    /** "−1.6k" (only when behind). */
    fun behindText(p: StepsPace): String? = p.behind.takeIf { it >= 100 }?.let { "−${PlanCalc.kSteps(it)}" }

    /** "20 min walk now → back on pace" (only when behind). */
    fun walkText(p: StepsPace): String? = p.walkMin?.let { "$it min walk now → back on pace" }

    /** "~1.2k/hour left". */
    fun perHourText(p: StepsPace): String? = p.perHour?.let { "~${PlanCalc.kSteps(it)}/hour left" }

    // ---------------------------------------------------------------- 9 · auto-swap

    enum class AutoMode { NORMAL, TRAVEL, MOVE }

    /** Travel content while travelling (the real trip or the preview), the move-day content on a move day, normal content otherwise. */
    fun autoMode(travelling: Boolean, moveDay: Boolean, autoOn: Boolean = true): AutoMode = when {
        !autoOn || !travelling -> AutoMode.NORMAL
        moveDay -> AutoMode.MOVE
        else -> AutoMode.TRAVEL
    }

    // ---------------------------------------------------------------- 1 / 6 · route line

    /** "shaded til 17:30" / "shaded all day" from the route's shade by hour (06..18, -1 unknown); null when not known or little shade. */
    fun shadeShort(byHour: List<Int>): String? {
        val known = (6..18).mapNotNull { h -> byHour.getOrNull(h - 6)?.takeIf { it >= 0 }?.let { h to it / 100.0 } }.toMap()
        if (known.isEmpty()) return null
        val s = RouteFinder.shadeSpan(known) ?: return null
        return when {
            s.startsWith("shaded until ") -> "shaded til " + s.removePrefix("shaded until ")
            s == "shaded all day" -> s
            else -> null
        }
    }

    /** The route's length: "loop 3.1 mi (5.0 km)", "4.1 mi (6.6 km) out & back"; null without a distance. */
    fun routeDist(outM: Double?, kindWord: String, reps: Int = 1): String? = outM?.takeIf { it > 0 }?.let {
        if (reps > 1) "$reps × " + (if (kindWord == "loop") "${Fmt.dist(it)} loop" else "${Fmt.dist(it * 2)} out & back")
        else if (kindWord == "loop") "loop ${Fmt.dist(it)}" else "${Fmt.dist(it * 2)} out & back"
    }
}
