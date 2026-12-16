package dev.subt.trainingwidget

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Race mode, the pure part (no Android): the same phase structure as travel ([TravelPhases]), with a race from the intervals.icu calendar
 * (RACE_A / RACE_B / RACE_C events) as its source.
 *
 *  - Taper (the build-in): the days before the race, by priority as everywhere else in the app ([Streaks.taperDays]: A 14, B 10, C 5).
 *  - Race day.
 *  - Build-out (7 or 14 days, [OUT_LENGTHS]): days 1–3 recovery (easy 30m or off, no SubT), days 4–7 back to normal length, days 8–14
 *    the refill toolkit ([BuildKit]).
 *
 * Travel + race overlap: race rules win. Wherever a day is both a race phase day and a travel phase day, the race phase is the one used for
 * the Today ticker, the picks, the notification profile ([PhaseNotify]) and the streak phase ([streakPhase]). The travel location rules
 * (run windows at the stop, the focus view) stay, since they are about where you are, not about load.
 */
object RacePhases {
    enum class Stage(val label: String) { TAPER("taper"), RACE_DAY("race day"), RECOVERY("recovery"), NORMAL("back to normal"), REFILL("refill") }

    /** [day] is 1-based within the stage's phase (taper: day of the taper; build-out: days after the race), [length] the phase's days, [toRace] days until the race. */
    data class Info(val race: Streaks.RaceRef, val stage: Stage, val day: Int, val length: Int, val toRace: Int) {
        val buildOut get() = stage == Stage.RECOVERY || stage == Stage.NORMAL || stage == Stage.REFILL
    }

    val OUT_LENGTHS = listOf(7, 14)
    const val DEFAULT_OUT = 14
    /** Build-out days 1..3 after the race: recovery. */
    const val RECOVERY_DAYS = 3
    /** Build-out days 4..7: back to normal length. From day 8: refill. */
    const val NORMAL_UNTIL = 7

    private val CATS = setOf("RACE_A", "RACE_B", "RACE_C")

    fun isRace(r: Streaks.RaceRef) = r.category in CATS

    fun taperStart(r: Streaks.RaceRef): LocalDate = r.date.minusDays(Streaks.taperDays(r.category))

    /**
     * The race phase of [d], or null. Race day first; then the taper of the nearest race ahead whose taper covers [d] (a taper wins over
     * the build-out of an earlier race); then the build-out of the most recent race within [buildOut] days.
     */
    fun on(d: LocalDate, races: List<Streaks.RaceRef>, buildOut: Int = DEFAULT_OUT): Info? {
        val rs = races.filter { isRace(it) }
        rs.firstOrNull { it.date == d }?.let { return Info(it, Stage.RACE_DAY, 1, 1, 0) }
        rs.filter { it.date.isAfter(d) && Streaks.taperDays(it.category) > 0 && !taperStart(it).isAfter(d) }.minByOrNull { it.date }?.let { r ->
            val len = Streaks.taperDays(r.category).toInt()
            return Info(r, Stage.TAPER, (ChronoUnit.DAYS.between(taperStart(r), d) + 1).toInt(), len, ChronoUnit.DAYS.between(d, r.date).toInt())
        }
        rs.filter { it.date.isBefore(d) && ChronoUnit.DAYS.between(it.date, d) <= buildOut }.maxByOrNull { it.date }?.let { r ->
            val k = ChronoUnit.DAYS.between(r.date, d).toInt()
            val st = when { k <= RECOVERY_DAYS -> Stage.RECOVERY; k <= NORMAL_UNTIL -> Stage.NORMAL; else -> Stage.REFILL }
            return Info(r, st, k, buildOut, -k)
        }
        return null
    }

    /** The whole window of the race's phases: the taper's first day to the build-out's last. */
    fun window(r: Streaks.RaceRef, buildOut: Int): Pair<LocalDate, LocalDate> = taperStart(r) to r.date.plusDays(buildOut.toLong())

    /** The refill part of the build-out (days 8..[buildOut] after the race), or null when the build-out is too short to have one. */
    fun refillWindow(r: Streaks.RaceRef, buildOut: Int): Pair<LocalDate, LocalDate>? =
        if (buildOut <= NORMAL_UNTIL) null else r.date.plusDays((NORMAL_UNTIL + 1).toLong()) to r.date.plusDays(buildOut.toLong())

    /** "Half Marathon Riverton" → "Half Marathon Riv…" (the ticker has one line). */
    fun short(name: String, max: Int = 18): String = name.trim().let { if (it.length <= max) it else it.take(max - 1).trimEnd() + "…" }

    /** "🏁 Half in 12 days · taper 3/14" / "🏁 Race day · Half" / "🏁 After Half · build-out day 2 of 14 · recovery". */
    fun ticker(i: Info): String = when (i.stage) {
        Stage.TAPER -> "🏁 ${short(i.race.name)} in ${i.toRace} day${if (i.toRace == 1) "" else "s"} · taper ${i.day}/${i.length}"
        Stage.RACE_DAY -> "🏁 Race day · ${short(i.race.name, 28)}"
        else -> "🏁 After ${short(i.race.name)} · build-out day ${i.day} of ${i.length} · ${i.stage.label}"
    }

    /**
     * The phase the streak rules use for [d] from the race side: the build-out days after recovery (days 4..[buildOut]) count as build-out
     * (above the zone doesn't break a streak, below it does, as in travel). Taper, race day and the 3 recovery days are already never
     * breaking in [Streaks] (taper status, race / recovery exemption), so they return null here; null also means "no race phase".
     */
    fun streakPhase(d: LocalDate, races: List<Streaks.RaceRef>, buildOut: Int = DEFAULT_OUT): TravelPhases.Phase? {
        val i = on(d, races, buildOut) ?: return null
        return if (i.stage == Stage.NORMAL || i.stage == Stage.REFILL) TravelPhases.Phase.BUILD_OUT else null
    }
}

/**
 * Which notifications go out in a race phase (pure, tested). Taper: no "more load" pushes (the load pace and gap, the week-at-risk fix,
 * missed-session fit-ins, the travel long-run and steps pushes, the steps-week-at-risk and walk-to-add notices); run-window and workout
 * nudges stay. Race day: only the race-morning notice (weather at the start, warm-up time) and the morning check. The morning check
 * ([NEVER_GATED]) is never held back, and outside a race phase nothing changes at all.
 */
object PhaseNotify {
    enum class Profile { NORMAL, TAPER, RACE_DAY }

    const val RACE_MORNING_ID = 120

    /** The morning check (id 1: the daily verdict with Form and the high-risk flags) is never gated by any phase: it goes out exactly as
     *  in normal mode, in a taper, on race day, in build-in / build-out and while travelling. */
    const val MORNING_CHECK_ID = 1
    val NEVER_GATED = setOf(MORNING_CHECK_ID)

    /** 22 missed-session options, 70 load pace, 71 load gap (one-tap add), 73 week at risk (its fix adds load), 111 travel long run,
     *  112 travel steps to 20k, 116 10k steps week at risk, 117 walk from steps to add. */
    val MORE_LOAD = setOf(22, 70, 71, 73, 111, 112, 116, 117)

    fun profile(i: RacePhases.Info?): Profile = when (i?.stage) {
        RacePhases.Stage.TAPER -> Profile.TAPER
        RacePhases.Stage.RACE_DAY -> Profile.RACE_DAY
        else -> Profile.NORMAL
    }

    fun allowed(id: Int, p: Profile): Boolean = id in NEVER_GATED || when (p) {
        Profile.NORMAL -> true
        Profile.TAPER -> id !in MORE_LOAD
        Profile.RACE_DAY -> id == RACE_MORNING_ID
    }

    /** Warm-up from 35 to 15 minutes before the start ([startMin] = minutes after midnight): (from, to). */
    fun warmUp(startMin: Int): Pair<Int, Int> = (startMin - 35).coerceAtLeast(0) to (startMin - 15).coerceAtLeast(0)

    /** The race-morning notice goes out from 05:00 (06:00 when the start is 08:00 or later), until the start. */
    fun raceMorningDue(nowMin: Int, startMin: Int?): Boolean {
        val from = if (startMin != null && startMin < 8 * 60) 5 * 60 else 6 * 60
        return nowMin >= from && (startMin == null || nowMin < startMin)
    }
}
