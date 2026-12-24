package dev.subt.trainingwidget

import android.content.Context
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.Locale

/**
 * Opening hours of the two gyms (Penn Campus Rec, 30 Nov: Potrock = Pottruck, and Fox), built in and editable in Settings → Gym:
 * per gym and weekday, plus dated exceptions (closed / holiday hours / break hours / custom hours, with optional gym prefix).
 * Everything here is pure except the small [Store] at the bottom, so it is all tested.
 */
object GymHours {
    enum class Kind(val label: String) { REGULAR("regular hours"), BREAK("break hours"), HOLIDAY("holiday hours"), CUSTOM("special hours"), CLOSED("closed") }

    /** One day's hours in minutes after midnight; [kind] CLOSED has no hours. */
    data class Day(val kind: Kind, val open: Int = 0, val close: Int = 0) {
        val isClosed get() = kind == Kind.CLOSED
        fun text() = if (isClosed) "closed" else "${hhmm(open)}–${hhmm(close)}"
    }

    /** A dated exception: [gym] null = both gyms. [open] / [close] are set for custom hours. */
    data class Exc(val from: LocalDate, val to: LocalDate, val kind: Kind, val open: Int? = null, val close: Int? = null, val gym: String? = null) {
        fun covers(d: LocalDate) = !d.isBefore(from) && !d.isAfter(to)
    }

    const val POTROCK = "Potrock"
    const val FOX = "Fox"
    val GYMS = listOf(POTROCK, FOX)
    const val SESSION_MIN = 15
    const val TRAVEL_DEFAULT = 20
    /** Spare minutes before the leave-by time at which the closing heads-up goes out. */
    const val HEADS_UP_SPARE = 15

    /** The name used in notifications (the app's chips say Potrock). */
    fun title(gym: String) = if (gym == POTROCK) "Pottruck" else gym

    fun hhmm(min: Int) = String.format(Locale.US, "%02d:%02d", min / 60, min % 60)
    fun parseTime(s: String): Int? {
        val m = Regex("""^\s*(\d{1,2}):(\d{2})\s*$""").find(s) ?: return null
        val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].toInt()
        return if (h in 0..24 && mi in 0..59) h * 60 + mi else null
    }

    private fun t(h: Int, m: Int = 0) = h * 60 + m

    /** Mon..Sun. Pottruck regular: Mon–Thu 06:00–23:30, Fri 06:00–22:00, Sat–Sun 08:00–22:00. */
    val REGULAR: List<Day> = List(7) { i ->
        when (i) {
            in 0..3 -> Day(Kind.REGULAR, t(6), t(23, 30))
            4 -> Day(Kind.REGULAR, t(6), t(22))
            else -> Day(Kind.REGULAR, t(8), t(22))
        }
    }
    val BREAK: List<Day> = List(7) { i -> if (i < 5) Day(Kind.BREAK, t(6), t(22)) else Day(Kind.BREAK, t(8), t(20)) }
    val HOLIDAY = Day(Kind.HOLIDAY, t(8), t(16))

    /** Fox regular (semester): Mon–Thu 06:00–20:00, Fri 06:00–16:00, Sat–Sun closed. */
    val FOX_REGULAR: List<Day> = List(7) { i ->
        when (i) {
            in 0..3 -> Day(Kind.REGULAR, t(6), t(20))
            4 -> Day(Kind.REGULAR, t(6), t(16))
            else -> Day(Kind.CLOSED)
        }
    }
    /** Fox on breaks: the reduced weekday schedule (Mon–Thu 07:00–17:00, Fri 07:00–13:00, weekends closed). Holidays: closed. */
    val FOX_BREAK: List<Day> = List(7) { i ->
        when (i) {
            in 0..3 -> Day(Kind.BREAK, t(7), t(17))
            4 -> Day(Kind.BREAK, t(7), t(13))
            else -> Day(Kind.CLOSED)
        }
    }
    fun regularFor(gym: String): List<Day> = if (gym == FOX) FOX_REGULAR else REGULAR

    /** The dated list from the backlog, in the editable text format. Fox is closed for its renovation until 17 Jan. */
    val DEFAULT_EXCEPTIONS = """
        # one per line: date or date..date, then closed | holiday | break | HH:MM-HH:MM (optional gym name first)
        2026-11-25 08:00-16:00
        2026-11-26..2026-11-27 closed
        2026-12-08..2026-12-20 break
        2026-12-21..2026-12-23 holiday
        2026-12-24..2026-12-27 closed
        2026-12-28..2026-12-31 holiday
        2027-01-01 closed
        2027-01-02..2027-01-03 holiday
        2027-01-04..2027-01-17 break
        Fox 2026-11-21..2027-01-17 closed
        # Fox reopens Mon 18 Jan 2027. Fox closes on university holidays (MLK Day, Independence Day, Labor Day, Thanksgiving Thu–Fri)
        Fox 2027-01-18 closed
    """.trimIndent()

    /** Parses the exceptions text; lines that don't parse are skipped (see [badLines]). */
    fun parseExceptions(text: String): List<Exc> = text.lines().mapNotNull { parseLine(it) }

    /** The lines of [text] that look like an entry but couldn't be read (for a warning in Settings). */
    fun badLines(text: String): List<String> = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") && parseLine(it) == null }

    fun parseLine(raw: String): Exc? {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#")) return null
        val m = Regex("""^(?:([A-Za-z]+)\s+)?(\d{4}-\d{2}-\d{2})(?:\s*(?:\.\.|to|–|—)\s*(\d{4}-\d{2}-\d{2}))?\s+(.+)$""", RegexOption.IGNORE_CASE).find(line) ?: return null
        val gymRaw = m.groupValues[1].ifEmpty { null }
        val gym = gymRaw?.let { g -> GYMS.firstOrNull { it.equals(g, true) } ?: if (g.equals("Pottruck", true)) POTROCK else return null }
        val from = runCatching { LocalDate.parse(m.groupValues[2]) }.getOrNull() ?: return null
        val to = m.groupValues[3].takeIf { it.isNotEmpty() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() ?: return null } ?: from
        if (to.isBefore(from)) return null
        val what = m.groupValues[4].trim().lowercase(Locale.US)
        return when {
            what.startsWith("closed") -> Exc(from, to, Kind.CLOSED, gym = gym)
            what.startsWith("holiday") -> Exc(from, to, Kind.HOLIDAY, gym = gym)
            what.startsWith("break") -> Exc(from, to, Kind.BREAK, gym = gym)
            else -> {
                val h = Regex("""^(\d{1,2}:\d{2})\s*[-–]\s*(\d{1,2}:\d{2})""").find(what) ?: return null
                val o = parseTime(h.groupValues[1]) ?: return null
                val c = parseTime(h.groupValues[2]) ?: return null
                if (c <= o) return null
                Exc(from, to, Kind.CUSTOM, o, c, gym)
            }
        }
    }

    /** Everything the rules need: weekly hours per gym (Mon..Sun, [Day] CLOSED allowed), exceptions and travel minutes. */
    data class Config(
        val weekly: Map<String, List<Day>> = GYMS.associateWith { regularFor(it) },
        val exceptions: List<Exc> = parseExceptions(DEFAULT_EXCEPTIONS),
        val travel: Map<String, Int> = GYMS.associateWith { TRAVEL_DEFAULT },
    ) {
        fun travelMin(gym: String) = travel[gym] ?: TRAVEL_DEFAULT
    }

    /** The exception that applies to [gym] on [d]: a gym-specific one beats a general one; later lines beat earlier ones. */
    fun exceptionFor(cfg: Config, gym: String, d: LocalDate): Exc? {
        val hits = cfg.exceptions.filter { it.covers(d) && (it.gym == null || it.gym == gym) }
        return hits.lastOrNull { it.gym == gym } ?: hits.lastOrNull()
    }

    /** What [gym] does on [d]. */
    fun hoursFor(cfg: Config, gym: String, d: LocalDate): Day {
        val dow = d.dayOfWeek.value - 1
        val regular = cfg.weekly[gym]?.getOrNull(dow) ?: regularFor(gym)[dow]
        val e = exceptionFor(cfg, gym, d) ?: return regular
        return when (e.kind) {
            Kind.CLOSED -> Day(Kind.CLOSED)
            Kind.HOLIDAY -> if (gym == FOX) Day(Kind.CLOSED) else HOLIDAY
            Kind.BREAK -> if (gym == FOX) FOX_BREAK[dow] else BREAK[dow]
            Kind.CUSTOM -> Day(Kind.CUSTOM, e.open ?: 0, e.close ?: 0)
            Kind.REGULAR -> regular
        }
    }

    /** True when the day differs from the gym's normal weekday: shorter or longer hours, or closed. */
    fun isSpecial(cfg: Config, gym: String, d: LocalDate): Boolean {
        val h = hoursFor(cfg, gym, d)
        val regular = cfg.weekly[gym]?.getOrNull(d.dayOfWeek.value - 1) ?: regularFor(gym)[d.dayOfWeek.value - 1]
        return h.kind != Kind.REGULAR && (h.isClosed || h.open != regular.open || h.close != regular.close)
    }

    /**
     * The gym to use on [d]: the one you chose, unless it is closed for its own renovation or closure (a gym-specific
     * closure, like Fox until 17 Jan) and the other one is open: then the other one (Fox → Pottruck).
     */
    fun effectiveGym(cfg: Config, chosen: String, d: LocalDate): String {
        val own = exceptionFor(cfg, chosen, d)
        if (own?.kind == Kind.CLOSED && own.gym == chosen) {
            val other = GYMS.firstOrNull { it != chosen && !hoursFor(cfg, it, d).isClosed }
            if (other != null) return other
        }
        return chosen
    }

    // ---------------------------------------------------------------- leave-by maths

    /** The last minute to leave so that travel and the session end before closing. */
    fun leaveBy(close: Int, travel: Int, session: Int = SESSION_MIN) = close - travel - session

    /** The closing heads-up goes out once the time left before closing reaches session + travel + 15 min. */
    fun headsUpAt(close: Int, travel: Int, session: Int = SESSION_MIN) = close - (session + travel + HEADS_UP_SPARE)

    /** "Pottruck closes 21:00 · leave by 20:15 (20 min there + 25 min session)". */
    fun closingText(gym: String, close: Int, travel: Int, session: Int = SESSION_MIN) =
        "${title(gym)} closes ${hhmm(close)} · leave by ${hhmm(leaveBy(close, travel, session))} ($travel min there + $session min session)"

    fun lastCallText(gym: String, close: Int, travel: Int, session: Int = SESSION_MIN) =
        "Last call: leave now to fit your session before ${title(gym)} closes at ${hhmm(close)} ($travel min there + $session min session)"

    /** Which closing-day notice is due at [nowMin]: HEADS_UP from the heads-up time, LAST_CALL from the leave-by time, NONE after it is too late. */
    enum class Closing { NONE, HEADS_UP, LAST_CALL, TOO_LATE }

    fun closingState(nowMin: Int, open: Int, close: Int, travel: Int, session: Int = SESSION_MIN): Closing {
        val by = leaveBy(close, travel, session)
        return when {
            nowMin < open || nowMin < headsUpAt(close, travel, session) -> Closing.NONE
            nowMin > by + 10 -> Closing.TOO_LATE
            nowMin >= by -> Closing.LAST_CALL
            else -> Closing.HEADS_UP
        }
    }

    // ---------------------------------------------------------------- special days

    /**
     * The early notice on a special day. [runWindow] is the day's run window text ("11:00–12:00") while today's run is still to do, else null.
     * Closed: "Pottruck closed today. Iso session at home, or move gym to tomorrow?".
     */
    fun specialNotice(gym: String, h: Day, travel: Int, runWindow: String?, session: Int = SESSION_MIN): String {
        if (h.isClosed) return "${title(gym)} closed today. Iso session at home, or move gym to tomorrow?"
        val by = hhmm(leaveBy(h.close, travel, session))
        val head = "${title(gym)} open ${hhmm(h.open)}–${hhmm(h.close)} today (${h.kind.label})"
        return if (runWindow != null) "$head · run $runWindow window, then gym by $by" else "$head · gym by $by"
    }

    // ---------------------------------------------------------------- run, then gym (stacked)

    /** Gym mid-run: you run to the gym, lift, then run the last [RUN_TAIL_MIN] minutes afterwards. */
    const val RUN_TAIL_MIN = 12

    /** Minutes into the run when you reach the gym. */
    fun gymAtMin(runMin: Int) = (runMin - RUN_TAIL_MIN).coerceAtLeast(0)

    /** Latest time to start today's run and still reach the gym with [session] min before closing ([travel] is run, so not added). */
    @Suppress("UNUSED_PARAMETER")
    fun stackStartBy(close: Int, travel: Int, runMin: Int, session: Int = SESSION_MIN) = close - session - gymAtMin(runMin)

    enum class Stack { NONE, HEADS_UP, MISSED }

    /** HEADS_UP from 45 min before [stackStartBy] until it; MISSED once it has passed and the gym is still open; else NONE. */
    fun stackState(nowMin: Int, open: Int, close: Int, travel: Int, runMin: Int, session: Int = SESSION_MIN): Stack {
        val by = stackStartBy(close, travel, runMin, session)
        return when {
            nowMin >= close -> Stack.NONE
            nowMin > by -> Stack.MISSED
            nowMin >= by - 45 && by + gymAtMin(runMin) >= open -> Stack.HEADS_UP
            else -> Stack.NONE
        }
    }

    /** "Start your 1h03 run by 18:54: run to Pottruck, 15 min gym before it closes at 20:00, last 12 min after". */
    fun stackText(gym: String, close: Int, travel: Int, runMin: Int, session: Int = SESSION_MIN) =
        "Start your ${Fmt.dur(runMin)} run by ${hhmm(stackStartBy(close, travel, runMin, session))}: run to ${title(gym)}, $session min gym before it closes at ${hhmm(close)}, last ${minOf(RUN_TAIL_MIN, runMin)} min after"

    /**
     * The run window's gym line (only when the gym squeezes the window; the window itself never shrinks, the gym is optional):
     * "Gym at risk: to fit it mid-run, start by 18:54 (closes 20:00)".
     * Null when the gym fits anywhere in the window, or the latest start has already passed (the late nudge covers that).
     */
    fun squeezeText(close: Int, travel: Int, runMin: Int, winStart: Int, winEnd: Int, nowMin: Int, session: Int = SESSION_MIN): String? {
        val by = stackStartBy(close, travel, runMin, session)
        if (by >= winEnd - runMin || by < nowMin) return null
        return if (by < winStart) "Gym at risk: it won't fit mid-run in this window (closes ${hhmm(close)}). The run still fits"
        else "Gym at risk: to fit it mid-run, start by ${hhmm(by)} (closes ${hhmm(close)})"
    }

    fun stackMissedText(gym: String, close: Int, session: Int = SESSION_MIN) =
        "${title(gym)} closes ${hhmm(close)}, so it won't fit after the run. Run first anyway, then $session min of holds at home, or move gym to tomorrow"

    // ---------------------------------------------------------------- the run-first rule

    /**
     * Gym nudges (after-run, closing, last call) only start once today's run is logged, is impossible (no usable window left, or
     * swapped away), or there was none planned. While the run is pending nothing nags about the gym. The early special-day
     * notice is the one exception and does not use this.
     */
    fun nudgesOpen(runPlanned: Boolean, runDone: Boolean, runImpossible: Boolean): Boolean = !runPlanned || runDone || runImpossible

    // ---------------------------------------------------------------- stored settings

    object Store {
        private fun sp(ctx: Context) = ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE)

        fun exceptionsText(ctx: Context): String = sp(ctx).getString("gymh_exceptions", null) ?: DEFAULT_EXCEPTIONS
        fun setExceptionsText(ctx: Context, text: String) { sp(ctx).edit().putString("gymh_exceptions", text).apply(); runCatching { freezeForNextRelease(ctx) } }

        fun travel(ctx: Context, gym: String): Int = sp(ctx).getInt("gymh_travel_$gym", TRAVEL_DEFAULT)
        fun setTravel(ctx: Context, gym: String, min: Int) { sp(ctx).edit().putInt("gymh_travel_$gym", min.coerceIn(0, 120)).apply(); runCatching { freezeForNextRelease(ctx) } }

        /** Saved hours for one gym weekday (0 = Monday): "06:00-23:30" or "closed"; the built-in value when nothing is saved. */
        fun day(ctx: Context, gym: String, dow: Int): Day {
            val v = sp(ctx).getString("gymh_${gym}_$dow", null) ?: return regularFor(gym)[dow]
            if (v == "closed") return Day(Kind.CLOSED)
            val p = v.split("-")
            val o = p.getOrNull(0)?.let { parseTime(it) }
            val c = p.getOrNull(1)?.let { parseTime(it) }
            return if (o != null && c != null && c > o) Day(Kind.REGULAR, o, c) else regularFor(gym)[dow]
        }
        fun setDay(ctx: Context, gym: String, dow: Int, d: Day) {
            sp(ctx).edit().putString("gymh_${gym}_$dow", if (d.isClosed) "closed" else "${hhmm(d.open)}-${hhmm(d.close)}").apply()
            runCatching { freezeForNextRelease(ctx) }
        }

        fun resetHours(ctx: Context) {
            val e = sp(ctx).edit()
            for (g in GYMS) for (i in 0..6) e.remove("gymh_${g}_$i")
            e.remove("gymh_exceptions").apply()
            runCatching { freezeForNextRelease(ctx) }
        }

        private fun enc(d: Day) = if (d.isClosed) "closed" else "${hhmm(d.open)}-${hhmm(d.close)}"

        /**
         * Bridge for the next release, which keeps gym names and hours only on the phone (slots gym1 / gym2): copies what
         * this phone uses today (names, weekly / break / holiday hours, travel, dates, default gym) into that format, so the
         * next release needs no re-entry. Runs at each app start and after each gym setting change, so later edits carry over.
         */
        fun freezeForNextRelease(ctx: Context) {
            val cfg = config(ctx)
            val e = sp(ctx).edit()
            for ((i, g) in GYMS.withIndex()) {
                val s = "gym${i + 1}"
                e.putString("gym_name_$s", g).putString("gym_title_$s", title(g))
                for (dow in 0..6) {
                    e.putString("gymh_${s}_$dow", enc(cfg.weekly[g]?.getOrNull(dow) ?: regularFor(g)[dow]))
                    e.putString("gymh_brk_${s}_$dow", enc(if (g == FOX) FOX_BREAK[dow] else BREAK[dow]))
                }
                e.putString("gymh_hol_$s", enc(if (g == FOX) Day(Kind.CLOSED) else HOLIDAY))
                e.putInt("gymh_travel_$s", cfg.travelMin(g))
            }
            e.putString("gymh_exceptions_v2", exceptionsText(ctx))
            e.putString("gym_default_slot", if (GymStore.defaultGym(ctx) == FOX) "gym2" else "gym1")
            e.putBoolean("gyms_v2", true).putBoolean("gyms_confirmed", true).apply()
        }

        fun config(ctx: Context) = Config(
            weekly = GYMS.associateWith { g -> List(7) { day(ctx, g, it) } },
            exceptions = parseExceptions(exceptionsText(ctx)),
            travel = GYMS.associateWith { travel(ctx, it) },
        )
    }

    val DOW_NAMES = DayOfWeek.entries.map { it.getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH) }
}
