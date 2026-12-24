package dev.subt.trainingwidget

import android.content.Context
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.Locale

/**
 * Opening hours of your two gyms. Names, hours and dates live only on this phone (Settings → Gym → Gyms); the code ships
 * made-up placeholders ("Gym A", "Gym B"). Per gym: weekly hours, break hours, holiday hours, travel time, plus dated
 * exceptions (closed / holiday / break / custom hours, with an optional gym name first).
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

    /** Opaque slot ids (stored in prefs keys); the names you see are stored per phone. */
    const val GYM_1 = "gym1"
    const val GYM_2 = "gym2"
    val GYMS = listOf(GYM_1, GYM_2)
    /** Placeholder names until you set your own. */
    val DEFAULT_NAMES = mapOf(GYM_1 to "Gym A", GYM_2 to "Gym B")
    const val SESSION_MIN = 15
    const val TRAVEL_DEFAULT = 20
    /** Spare minutes before the leave-by time at which the closing heads-up goes out. */
    const val HEADS_UP_SPARE = 15

    fun hhmm(min: Int) = String.format(Locale.US, "%02d:%02d", min / 60, min % 60)
    fun parseTime(s: String): Int? {
        val m = Regex("""^\s*(\d{1,2}):(\d{2})\s*$""").find(s) ?: return null
        val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].toInt()
        return if (h in 0..24 && mi in 0..59) h * 60 + mi else null
    }

    private fun t(h: Int, m: Int = 0) = h * 60 + m

    // Made-up placeholder hours (yours are set in Settings and kept on the phone).
    /** Gym A regular: Mon–Thu 06:30–22:30, Fri 06:30–21:00, Sat–Sun 09:00–19:00. */
    val REGULAR: List<Day> = List(7) { i ->
        when (i) {
            in 0..3 -> Day(Kind.REGULAR, t(6, 30), t(22, 30))
            4 -> Day(Kind.REGULAR, t(6, 30), t(21))
            else -> Day(Kind.REGULAR, t(9), t(19))
        }
    }
    /** Gym A break hours: Mon–Fri 07:00–20:00, Sat–Sun 09:00–17:00. */
    val BREAK: List<Day> = List(7) { i -> if (i < 5) Day(Kind.BREAK, t(7), t(20)) else Day(Kind.BREAK, t(9), t(17)) }
    /** Gym A holiday hours. */
    val HOLIDAY = Day(Kind.HOLIDAY, t(10), t(15))

    /** Gym B regular: Mon–Thu 07:00–21:00, Fri 07:00–17:00, Sat–Sun closed. */
    val B_REGULAR: List<Day> = List(7) { i ->
        when (i) {
            in 0..3 -> Day(Kind.REGULAR, t(7), t(21))
            4 -> Day(Kind.REGULAR, t(7), t(17))
            else -> Day(Kind.CLOSED)
        }
    }
    /** Gym B break hours: Mon–Thu 08:00–18:00, Fri 08:00–14:00, weekends closed. Holidays: closed. */
    val B_BREAK: List<Day> = List(7) { i ->
        when (i) {
            in 0..3 -> Day(Kind.BREAK, t(8), t(18))
            4 -> Day(Kind.BREAK, t(8), t(14))
            else -> Day(Kind.CLOSED)
        }
    }
    fun regularFor(gym: String): List<Day> = if (gym == GYM_2) B_REGULAR else REGULAR
    fun breakFor(gym: String): List<Day> = if (gym == GYM_2) B_BREAK else BREAK
    fun holidayFor(gym: String): Day = if (gym == GYM_2) Day(Kind.CLOSED) else HOLIDAY

    /** No dates built in: you add your gyms' holidays, breaks and closures in Settings. */
    val DEFAULT_EXCEPTIONS = """
        # one per line: date or date..date, then closed | holiday | break | HH:MM-HH:MM (optional gym name first)
        # e.g.  2027-03-03..2027-03-05 break   or   Gym B 2027-03-10 closed
    """.trimIndent()

    /** Parses the exceptions text; lines that don't parse are skipped (see [badLines]). [names]: slot → gym name (or names) a line may start with. */
    fun parseExceptions(text: String, names: Map<String, List<String>> = defaultAliases()): List<Exc> = text.lines().mapNotNull { parseLine(it, names) }

    /** The lines of [text] that look like an entry but couldn't be read (for a warning in Settings). */
    fun badLines(text: String, names: Map<String, List<String>> = defaultAliases()): List<String> =
        text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") && parseLine(it, names) == null }

    /** Slot → the names a dated line may start with: the placeholder name and the slot id. */
    fun defaultAliases(): Map<String, List<String>> = GYMS.associateWith { listOfNotNull(DEFAULT_NAMES[it], it) }

    fun parseLine(raw: String, names: Map<String, List<String>> = defaultAliases()): Exc? {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#")) return null
        // an optional gym name first (names may have spaces); the longest matching name wins
        val hit = names.flatMap { (slot, ns) -> ns.filter { it.isNotBlank() }.map { it.trim() to slot } }
            .sortedByDescending { it.first.length }
            .firstOrNull { (n, _) -> line.length > n.length && line.regionMatches(0, n, 0, n.length, ignoreCase = true) && line[n.length].isWhitespace() }
        if (hit == null && !line[0].isDigit()) return null
        val gym = hit?.second
        val rest = if (hit != null) line.substring(hit.first.length).trim() else line
        val m = Regex("""^(\d{4}-\d{2}-\d{2})(?:\s*(?:\.\.|to|–|—)\s*(\d{4}-\d{2}-\d{2}))?\s+(.+)$""", RegexOption.IGNORE_CASE).find(rest) ?: return null
        val from = runCatching { LocalDate.parse(m.groupValues[1]) }.getOrNull() ?: return null
        val to = m.groupValues[2].takeIf { it.isNotEmpty() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() ?: return null } ?: from
        if (to.isBefore(from)) return null
        val what = m.groupValues[3].trim().lowercase(Locale.US)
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

    /** After a rename: lines that start with [old] start with [new] instead (case-insensitive, whole name only). */
    fun renameInExceptions(text: String, old: String, new: String): String {
        val o = old.trim(); val n = new.trim()
        if (o.isEmpty() || n.isEmpty() || o == n) return text
        return text.lines().joinToString("\n") { raw ->
            val lead = raw.takeWhile { it.isWhitespace() }
            val line = raw.substring(lead.length)
            if (line.length > o.length && line.regionMatches(0, o, 0, o.length, ignoreCase = true) && line[o.length].isWhitespace()) lead + n + line.substring(o.length) else raw
        }
    }

    /** Everything the rules need: weekly / break / holiday hours per gym (Mon..Sun, [Day] CLOSED allowed), exceptions, travel minutes and names. */
    data class Config(
        val weekly: Map<String, List<Day>> = GYMS.associateWith { regularFor(it) },
        val exceptions: List<Exc> = parseExceptions(DEFAULT_EXCEPTIONS),
        val travel: Map<String, Int> = GYMS.associateWith { TRAVEL_DEFAULT },
        val names: Map<String, String> = DEFAULT_NAMES,
        val titles: Map<String, String> = emptyMap(),
        val breaks: Map<String, List<Day>> = GYMS.associateWith { breakFor(it) },
        val holiday: Map<String, Day> = GYMS.associateWith { holidayFor(it) },
    ) {
        fun travelMin(gym: String) = travel[gym] ?: TRAVEL_DEFAULT
        /** The gym's short name (chips, Hevy routine "Isometric · name"). */
        fun name(gym: String): String = names[gym]?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_NAMES[gym] ?: gym
        /** The name used in notifications and run-window lines: its own "name in alerts" if set, else [name]. */
        fun title(gym: String): String = titles[gym]?.trim()?.takeIf { it.isNotEmpty() } ?: name(gym)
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
            Kind.HOLIDAY -> (cfg.holiday[gym] ?: holidayFor(gym)).let { if (it.isClosed) it else it.copy(kind = Kind.HOLIDAY) }
            Kind.BREAK -> (cfg.breaks[gym]?.getOrNull(dow) ?: breakFor(gym)[dow]).let { if (it.isClosed) it else it.copy(kind = Kind.BREAK) }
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
     * closure line, like "Gym B 2027-03-01..2027-03-20 closed") and the other one is open: then the other one.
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

    /** "Gym A closes 21:00 · leave by 20:15 (20 min there + 25 min session)". */
    fun closingText(name: String, close: Int, travel: Int, session: Int = SESSION_MIN) =
        "$name closes ${hhmm(close)} · leave by ${hhmm(leaveBy(close, travel, session))} ($travel min there + $session min session)"

    fun lastCallText(name: String, close: Int, travel: Int, session: Int = SESSION_MIN) =
        "Last call: leave now to fit your session before $name closes at ${hhmm(close)} ($travel min there + $session min session)"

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
     * Closed: "Gym A closed today. Iso session at home, or move gym to tomorrow?".
     */
    fun specialNotice(name: String, h: Day, travel: Int, runWindow: String?, session: Int = SESSION_MIN): String {
        if (h.isClosed) return "$name closed today. Iso session at home, or move gym to tomorrow?"
        val by = hhmm(leaveBy(h.close, travel, session))
        val head = "$name open ${hhmm(h.open)}–${hhmm(h.close)} today (${h.kind.label})"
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

    /** "Start your 1h03 run by 18:54: run to Gym A, 15 min gym before it closes at 20:00, last 12 min after". */
    fun stackText(name: String, close: Int, travel: Int, runMin: Int, session: Int = SESSION_MIN) =
        "Start your ${Fmt.dur(runMin)} run by ${hhmm(stackStartBy(close, travel, runMin, session))}: run to $name, $session min gym before it closes at ${hhmm(close)}, last ${minOf(RUN_TAIL_MIN, runMin)} min after"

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

    fun stackMissedText(name: String, close: Int, session: Int = SESSION_MIN) =
        "$name closes ${hhmm(close)}, so it won't fit after the run. Run first anyway, then $session min of holds at home, or move gym to tomorrow"

    // ---------------------------------------------------------------- the run-first rule

    /**
     * Gym nudges (after-run, closing, last call) only start once today's run is logged, is impossible (no usable window left, or
     * swapped away), or there was none planned. While the run is pending nothing nags about the gym. The early special-day
     * notice is the one exception and does not use this.
     */
    fun nudgesOpen(runPlanned: Boolean, runDone: Boolean, runImpossible: Boolean): Boolean = !runPlanned || runDone || runImpossible

    // ---------------------------------------------------------------- moving older settings (pure, tested)

    const val ISO_PREFIX = "Isometric · "

    /**
     * The gym names an older version left on this phone, in order: the "Isometric · <gym>" routines this app created in Hevy,
     * then the default gym you picked, then gyms whose hours or travel time you edited (keys "gymh_<gym>_<0-6>",
     * "gymh_travel_<gym>"). Slot ids and the new keys are skipped. At most two.
     */
    fun legacyNames(routineTitles: List<String>, defaultGym: String?, keys: Collection<String>): List<String> {
        val out = LinkedHashSet<String>()
        for (t in routineTitles) if (t.startsWith(ISO_PREFIX)) out += t.removePrefix(ISO_PREFIX).trim()
        defaultGym?.trim()?.let { out += it }
        val day = Regex("""^gymh_(.+)_([0-6])$""")
        val trav = Regex("""^gymh_travel_(.+)$""")
        for (k in keys.sorted()) {
            val g = trav.find(k)?.groupValues?.get(1) ?: day.find(k)?.groupValues?.get(1) ?: continue
            if (g.startsWith("brk_") || g.startsWith("travel_")) continue
            out += g
        }
        return out.filter { it.isNotBlank() && it !in GYMS }.take(2)
    }

    /** "06:00-23:30" or "closed" → a [Day] of [kind]; null when it can't be read. */
    fun decodeDay(v: String?, kind: Kind): Day? {
        if (v == null) return null
        if (v == "closed") return Day(Kind.CLOSED)
        val p = v.split("-")
        val o = p.getOrNull(0)?.let { parseTime(it) }
        val c = p.getOrNull(1)?.let { parseTime(it) }
        return if (o != null && c != null && c > o) Day(kind, o, c) else null
    }
    fun encodeDay(d: Day) = if (d.isClosed) "closed" else "${hhmm(d.open)}-${hhmm(d.close)}"

    // ---------------------------------------------------------------- stored settings (only on this phone)

    object Store {
        private fun sp(ctx: Context) = ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE)

        /**
         * One-time move to per-phone gym settings. If the bridge release already wrote them ("gyms_v2"), nothing to do.
         * Otherwise the names an older version left behind (see [legacyNames]) and any hours, travel times and dates you had
         * edited are copied into slots gym1 / gym2. Nothing is deleted. The setup card stays until you confirm.
         */
        fun migrate(ctx: Context) {
            val p = sp(ctx)
            if (p.getBoolean("gyms_v2", false)) return
            val all = p.all
            val routines = runCatching { org.json.JSONObject(p.getString("gym_routine_ids", "{}") ?: "{}").keys().asSequence().toList() }.getOrDefault(emptyList())
            val oldDefault = p.getString("gym_default", null)
            val legacy = legacyNames(routines, oldDefault, all.keys)
            val e = p.edit()
            for ((i, old) in legacy.withIndex()) {
                val s = GYMS[i]
                e.putString("gym_name_$s", old)
                for (dow in 0..6) (all["gymh_${old}_$dow"] as? String)?.let { e.putString("gymh_${s}_$dow", it) }
                (all["gymh_travel_$old"] as? Int)?.let { e.putInt("gymh_travel_$s", it) }
            }
            (all["gymh_exceptions"] as? String)?.let { e.putString("gymh_exceptions_v2", it) }
            oldDefault?.let { d -> legacy.indexOf(d).takeIf { it >= 0 }?.let { e.putString("gym_default_slot", GYMS[it]) } }
            e.putBoolean("gyms_v2", true).apply()
        }

        /** True until you have looked at your gym names and hours once (the one-time card on the Gym card and in Settings). */
        fun needsSetup(ctx: Context): Boolean { migrate(ctx); return !sp(ctx).getBoolean("gyms_confirmed", false) }
        fun confirmSetup(ctx: Context) = sp(ctx).edit().putBoolean("gyms_confirmed", true).apply()

        fun name(ctx: Context, gym: String): String { migrate(ctx); return sp(ctx).getString("gym_name_$gym", null)?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_NAMES[gym] ?: gym }
        /** The name in notifications ("name in alerts"); the short name when not set. */
        fun title(ctx: Context, gym: String): String = sp(ctx).getString("gym_title_$gym", null)?.trim()?.takeIf { it.isNotEmpty() } ?: name(ctx, gym)
        fun ownTitle(ctx: Context, gym: String): String = sp(ctx).getString("gym_title_$gym", null)?.trim().orEmpty()

        /** Renames a gym; dated lines that started with the old name follow it. */
        fun setName(ctx: Context, gym: String, value: String) {
            val v = value.trim().take(40)
            if (v.isEmpty()) return
            val old = name(ctx, gym)
            val text = exceptionsText(ctx)
            val renamed = renameInExceptions(text, old, v)
            val e = sp(ctx).edit().putString("gym_name_$gym", v)
            if (renamed != text) e.putString("gymh_exceptions_v2", renamed)
            e.apply()
        }
        fun setTitle(ctx: Context, gym: String, value: String) = sp(ctx).edit().putString("gym_title_$gym", value.trim().take(40)).apply()

        fun exceptionsText(ctx: Context): String { migrate(ctx); return sp(ctx).getString("gymh_exceptions_v2", null) ?: DEFAULT_EXCEPTIONS }
        fun setExceptionsText(ctx: Context, text: String) { migrate(ctx); sp(ctx).edit().putString("gymh_exceptions_v2", text).apply() }

        fun travel(ctx: Context, gym: String): Int { migrate(ctx); return sp(ctx).getInt("gymh_travel_$gym", TRAVEL_DEFAULT) }
        fun setTravel(ctx: Context, gym: String, min: Int) { migrate(ctx); sp(ctx).edit().putInt("gymh_travel_$gym", min.coerceIn(0, 120)).apply() }

        /** Saved hours for one gym weekday (0 = Monday): "06:00-23:30" or "closed"; the placeholder when nothing is saved. */
        fun day(ctx: Context, gym: String, dow: Int): Day { migrate(ctx); return decodeDay(sp(ctx).getString("gymh_${gym}_$dow", null), Kind.REGULAR) ?: regularFor(gym)[dow] }
        fun setDay(ctx: Context, gym: String, dow: Int, d: Day) { migrate(ctx); sp(ctx).edit().putString("gymh_${gym}_$dow", encodeDay(d)).apply() }

        /** Break hours for one weekday (used on dates marked "break"). */
        fun breakDay(ctx: Context, gym: String, dow: Int): Day { migrate(ctx); return decodeDay(sp(ctx).getString("gymh_brk_${gym}_$dow", null), Kind.BREAK) ?: breakFor(gym)[dow] }
        fun setBreakDay(ctx: Context, gym: String, dow: Int, d: Day) { migrate(ctx); sp(ctx).edit().putString("gymh_brk_${gym}_$dow", encodeDay(d)).apply() }

        /** Holiday hours (used on dates marked "holiday"). */
        fun holiday(ctx: Context, gym: String): Day { migrate(ctx); return decodeDay(sp(ctx).getString("gymh_hol_$gym", null), Kind.HOLIDAY) ?: holidayFor(gym) }
        fun setHoliday(ctx: Context, gym: String, d: Day) { migrate(ctx); sp(ctx).edit().putString("gymh_hol_$gym", encodeDay(d)).apply() }

        /** Clears your hours and dates (names and travel stay): back to the made-up placeholders. */
        fun resetHours(ctx: Context) {
            val e = sp(ctx).edit()
            for (g in GYMS) { for (i in 0..6) { e.remove("gymh_${g}_$i"); e.remove("gymh_brk_${g}_$i") }; e.remove("gymh_hol_$g") }
            e.remove("gymh_exceptions_v2").apply()
        }

        /** Slot → the names a dated line may start with (name, name in alerts, slot id). */
        fun aliases(ctx: Context): Map<String, List<String>> = GYMS.associateWith { listOf(name(ctx, it), title(ctx, it), it).distinct() }

        fun config(ctx: Context): Config {
            migrate(ctx)
            return Config(
                weekly = GYMS.associateWith { g -> List(7) { day(ctx, g, it) } },
                exceptions = parseExceptions(exceptionsText(ctx), aliases(ctx)),
                travel = GYMS.associateWith { travel(ctx, it) },
                names = GYMS.associateWith { name(ctx, it) },
                titles = GYMS.associateWith { ownTitle(ctx, it) },
                breaks = GYMS.associateWith { g -> List(7) { breakDay(ctx, g, it) } },
                holiday = GYMS.associateWith { holiday(ctx, it) },
            )
        }
    }

    val DOW_NAMES = DayOfWeek.entries.map { it.getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH) }
}
