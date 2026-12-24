package dev.subt.trainingwidget

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Race mode, the pure part (no Android): the same phase structure as travel ([TravelPhases]), with a race from the intervals.icu calendar
 * (RACE_A / RACE_B / RACE_C events) as its source.
 *
 *  - Taper (the build-in): the days before the race, by priority as everywhere else in the app ([Streaks.taperDays]: A 14, B 10, C 5).
 *  - Race day.
 *  - Build-out (7 or 14 days, [OUT_LENGTHS]; by default 7 after a C race, 14 after an A or B race, [defaultOut]): days 1–3 recovery (easy 30m or off, no SubT), days 4–7 back to normal length, days 8–14
 *    the refill toolkit ([BuildKit]).
 *
 * Travel + race overlap: race rules win. Wherever a day is both a race phase day and a travel phase day, the race phase is the one used for
 * the Today ticker, the picks, the notification profile ([PhaseNotify]) and the streak phase ([streakPhase]), except that a travel day stays a
 * travel day for the streaks ([dayPhase]). The travel location rules (run windows at the stop, the focus view) stay, since they are about
 * where you are, not about load.
 */
object RacePhases {
    enum class Stage(val label: String) { TAPER("taper"), RACE_DAY("race day"), RECOVERY("recovery"), NORMAL("back to normal"), REFILL("refill") }

    /** [day] is 1-based within the stage's phase (taper: day of the taper; build-out: days after the race), [length] the phase's days, [toRace] days until the race. */
    data class Info(val race: Streaks.RaceRef, val stage: Stage, val day: Int, val length: Int, val toRace: Int) {
        val buildOut get() = stage == Stage.RECOVERY || stage == Stage.NORMAL || stage == Stage.REFILL
    }

    val OUT_LENGTHS = listOf(7, 14)
    const val DEFAULT_OUT = 14
    /** A C race's build-out by default: frequent C races would otherwise keep the app out of normal mode. */
    const val C_OUT = 7

    /** The build-out after a race of [category] when none is chosen: 7 days after a C race, 14 after an A or B race. */
    fun defaultOut(category: String): Int = if (category == "RACE_C") C_OUT else DEFAULT_OUT

    /** The build-out of [r]: the chosen length ([buildOut]), else its priority's default. */
    fun outFor(r: Streaks.RaceRef, buildOut: Int?): Int = buildOut ?: defaultOut(r.category)
    /** Build-out days 1..3 after the race: recovery. */
    const val RECOVERY_DAYS = 3
    /** Build-out days 4..7: back to normal length. From day 8: refill. */
    const val NORMAL_UNTIL = 7

    private val CATS = setOf("RACE_A", "RACE_B", "RACE_C")

    fun isRace(r: Streaks.RaceRef) = r.category in CATS

    fun taperStart(r: Streaks.RaceRef): LocalDate = r.date.minusDays(Streaks.taperDays(r.category))

    /**
     * The race phase of [d], or null. Race day first; then the taper of the nearest race ahead whose taper covers [d] (a taper wins over
     * the build-out of an earlier race); then the build-out of the most recent race within its build-out ([buildOut], null: by priority,
     * [defaultOut]).
     */
    fun on(d: LocalDate, races: List<Streaks.RaceRef>, buildOut: Int? = null): Info? {
        val rs = races.filter { isRace(it) }
        rs.firstOrNull { it.date == d }?.let { return Info(it, Stage.RACE_DAY, 1, 1, 0) }
        rs.filter { it.date.isAfter(d) && Streaks.taperDays(it.category) > 0 && !taperStart(it).isAfter(d) }.minByOrNull { it.date }?.let { r ->
            val len = Streaks.taperDays(r.category).toInt()
            return Info(r, Stage.TAPER, (ChronoUnit.DAYS.between(taperStart(r), d) + 1).toInt(), len, ChronoUnit.DAYS.between(d, r.date).toInt())
        }
        rs.filter { it.date.isBefore(d) && ChronoUnit.DAYS.between(it.date, d) <= outFor(it, buildOut) }.maxByOrNull { it.date }?.let { r ->
            val k = ChronoUnit.DAYS.between(r.date, d).toInt()
            val st = when { k <= RECOVERY_DAYS -> Stage.RECOVERY; k <= NORMAL_UNTIL -> Stage.NORMAL; else -> Stage.REFILL }
            return Info(r, st, k, outFor(r, buildOut), -k)
        }
        return null
    }

    /** The whole window of the race's phases: the taper's first day to the build-out's last. */
    fun window(r: Streaks.RaceRef, buildOut: Int?): Pair<LocalDate, LocalDate> = taperStart(r) to r.date.plusDays(outFor(r, buildOut).toLong())

    /** The refill part of the build-out (days 8..[buildOut] after the race), or null when the build-out is too short to have one. */
    fun refillWindow(r: Streaks.RaceRef, buildOut: Int?): Pair<LocalDate, LocalDate>? = outFor(r, buildOut).let { out ->
        if (out <= NORMAL_UNTIL) null else r.date.plusDays((NORMAL_UNTIL + 1).toLong()) to r.date.plusDays(out.toLong())
    }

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
    fun streakPhase(d: LocalDate, races: List<Streaks.RaceRef>, buildOut: Int? = null): TravelPhases.Phase? {
        val i = on(d, races.filter { !it.date.isBefore(STREAK_FROM) }, buildOut) ?: return null
        return if (i.stage == Stage.NORMAL || i.stage == Stage.REFILL) TravelPhases.Phase.BUILD_OUT else null
    }

    /** Race mode's start: the build-out streak leniency applies only to races on or after this day, so streaks already earned (and their
     *  history, whatever the 7 / 14 day choice) never shift. */
    val STREAK_FROM: LocalDate = LocalDate.of(2026, 12, 16)

    /** The phase the streak rules use for a day: a travel day stays a travel day; otherwise the race phase wins over the trip's. */
    fun dayPhase(travel: TravelPhases.Phase, race: TravelPhases.Phase?): TravelPhases.Phase =
        if (travel == TravelPhases.Phase.TRAVEL) TravelPhases.Phase.TRAVEL else race ?: travel
}

/**
 * Which notifications go out in a race phase (pure, tested). Outside a race phase nothing changes at all.
 *  - Taper, more than [POSITIVE_ONLY_DAYS] days out: no "more load" pushes ([MORE_LOAD], an explicit list); everything else as normal.
 *  - The last [POSITIVE_ONLY_DAYS] days before the race and race day: only positive, true notices ([preRaceAllowed]). A notice goes out only
 *    when its sender marked it positive (the race-morning notice, when the conditions at the start are good); weather, load, Form, "missed"
 *    and nag notices are held back.
 *    The morning check (id 1) follows this rule too: in those days it goes out only when the verdict is positive ([Verdict.positive]),
 *    otherwise it is skipped for the day; in every other phase (normal, travel, the rest of the taper, build-out) it is unchanged.
 *  - Always, in every phase: the notices that report the app's own writes and tap results ([WRITE_NOTICES], or any notice carrying
 *    Undo / Restore), so every write stays visible and undoable.
 */
object PhaseNotify {
    enum class Profile { NORMAL, TAPER, PRE_RACE, RACE_DAY }

    const val RACE_MORNING_ID = 120

    /** The morning check (id 1: the daily verdict with Form and the high-risk flags): as in normal mode everywhere except the last
     *  [POSITIVE_ONLY_DAYS] days before a race and race day, where it goes out only when the verdict is positive. */
    const val MORNING_CHECK_ID = 1
    /** Ids no phase ever holds back (none: the morning check follows the positive-only rule before a race). */
    val NEVER_GATED = emptySet<Int>()

    /** Days before the race (and race day) when only positive notices go out. */
    const val POSITIVE_ONLY_DAYS = 4

    /** The result of the one-tap "Add easy run" of the load-gap notice (71), on its own id so the taper hold of 71 never swallows it. */
    const val LOAD_ADD_RESULT_ID = 74

    /** Notices of the app's own writes and tap results: 40 update ready, 66 bike removed (Restore), 67 gym moved, 68 undo result,
     *  69 intervals.icu updated, 74 one-tap add result, 115 walk from steps added (Undo), 119 walks from steps added for past days (Undo).
     *  Never gated. */
    val WRITE_NOTICES = setOf(40, 66, 67, 68, 69, LOAD_ADD_RESULT_ID, 115, 119)

    /** "Do more load" pushes, held back in a taper: 22 missed-session options, 70 load pace, 71 load gap (one-tap add), 73 week at risk
     *  (its fix adds load), 111 travel long run, 112 travel steps to 20k, 116 10k steps week at risk, 117 walk from steps to add. */
    val MORE_LOAD = setOf(22, 70, 71, 73, 111, 112, 116, 117, LongBoostNotify.ASK_ID)

    fun profile(i: RacePhases.Info?): Profile = when (i?.stage) {
        RacePhases.Stage.TAPER -> if ((i?.toRace ?: Int.MAX_VALUE) <= POSITIVE_ONLY_DAYS) Profile.PRE_RACE else Profile.TAPER
        RacePhases.Stage.RACE_DAY -> Profile.RACE_DAY
        else -> Profile.NORMAL
    }

    /**
     * The last days before a race and race day: a notice goes out only when it reports the app's own write or a tap result ([WRITE_NOTICES],
     * or it carries Undo / Restore), or its sender marked it [positive] (true and positive; when the honest message isn't, it is skipped).
     */
    fun preRaceAllowed(id: Int, positive: Boolean, carriesUndo: Boolean = false): Boolean = carriesUndo || id in WRITE_NOTICES || positive

    /** [carriesUndo]: the notice has an Undo / Restore button (it reports a write). [positive]: the sender checked it is good news. */
    fun allowed(id: Int, p: Profile, carriesUndo: Boolean = false, positive: Boolean = false): Boolean =
        id in NEVER_GATED || carriesUndo || id in WRITE_NOTICES || when (p) {
            Profile.NORMAL -> true
            Profile.TAPER -> id !in MORE_LOAD
            Profile.PRE_RACE, Profile.RACE_DAY -> preRaceAllowed(id, positive, carriesUndo)
        }

    /** Warm-up from 35 to 15 minutes before the start ([startMin] = minutes after midnight): (from, to). */
    fun warmUp(startMin: Int): Pair<Int, Int> = (startMin - 35).coerceAtLeast(0) to (startMin - 15).coerceAtLeast(0)

    /** The race-morning notice goes out from 05:00 (06:00 when the start is 08:00 or later), until the start. */
    fun raceMorningDue(nowMin: Int, startMin: Int?): Boolean {
        val from = if (startMin != null && startMin < 8 * 60) 5 * 60 else 6 * 60
        return nowMin >= from && (startMin == null || nowMin < startMin)
    }

    /**
     * A true, positive line about the weather at the start, or null when it isn't clearly good (then the race-morning notice is skipped).
     * Good: [Weather.effTemp] 2–15 °C, rain chance up to 20 %, wind up to 20 km/h. "Cool and calm at the start, 48°F (9°C): great conditions".
     */
    fun goodRaceWeather(temp: Double?, feels: Double?, rainPct: Double?, windKmh: Double?): String? {
        val t = Weather.effTemp(temp, feels) ?: return null
        val rain = rainPct ?: return null
        if (t < 2.0 || t > 15.0 || rain > 20.0 || (windKmh ?: 0.0) > 20.0) return null
        val calm = (windKmh ?: 0.0) <= 12.0
        val feel = if (t <= 12.0) "Cool" else "Mild"
        return "$feel${if (calm) " and calm" else ""} at the start, ${Fmt.temp(t)}: great conditions"
    }
}
