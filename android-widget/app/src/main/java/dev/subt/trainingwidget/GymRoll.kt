package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * Missed gym sessions roll forward (pure rules, no Android). A planned gym session (iso or compound) that wasn't logged by the end of
 * its day moves to the next available day: the event keeps its content and only its date changes (a move, never a delete).
 *
 * Available means: no gym session on that day yet, the gym is open, never race day or the day before a race (the run plan comes first),
 * and for a compound also a SubT / TT / long-run day with the race rule (none in the 7 days before a race) and the time-trial rule
 * (none in the 3 days before a planned TT or CPT). A compound may replace an isometric session there (that iso is dropped from the day);
 * an isometric session only takes a free day, and when the rest of its week has none it is skipped for the week.
 */
object GymRoll {
    /** A gym session in the calendar: iso or compound, with its intervals.icu event when there is one. */
    class Item(val date: LocalDate, val kind: Gym.Kind, val lift: Gym.Lift?, val eventId: Long?)

    /** [replaces]: the isometric session on the target day that the moved compound takes the place of. */
    class Move(val item: Item, val to: LocalDate, val replaces: Item?)

    class Result(val moves: List<Move>, val skipped: List<Item>)

    /** How far ahead of today a missed compound may look for a hard day. */
    const val COMPOUND_REACH_DAYS = 10
    /** Missed sessions older than this are left alone. */
    const val LOOKBACK_DAYS = 7

    private fun weekEnd(d: LocalDate): LocalDate = d.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))

    /**
     * [missed]: planned sessions on days before [today] that weren't logged. [planned]: every gym session already in the calendar from
     * [today] on (date → item); [busy]: days that already hold a done gym session (a logged one can't take another).
     * [open]: whether the gym is open on a day. Missed sessions are handled oldest first; each takes a day nobody else has taken.
     */
    fun plan(
        missed: List<Item>, planned: Map<LocalDate, Item>, busy: Set<LocalDate>, days: List<Gym.DayIn>, today: LocalDate,
        open: (LocalDate) -> Boolean,
    ): Result {
        val byDate = days.associateBy { it.date }
        val taken = HashMap<LocalDate, Item>(planned)
        val moves = ArrayList<Move>(); val skipped = ArrayList<Item>()
        for (m in missed.filter { !it.date.isBefore(today.minusDays(LOOKBACK_DAYS.toLong())) && it.date.isBefore(today) && it.kind != Gym.Kind.NONE }.sortedBy { it.date }) {
            val last = if (m.kind == Gym.Kind.COMPOUND) today.plusDays(COMPOUND_REACH_DAYS.toLong()) else weekEnd(m.date)
            var d = maxOf(m.date.plusDays(1), today)
            var found: Move? = null
            while (!d.isAfter(last)) {
                val there = taken[d]
                val free = d !in busy && Gym.gymAllowed(d, byDate) && open(d)
                if (free) {
                    if (m.kind == Gym.Kind.ISO && there == null) { found = Move(m, d, null); break }
                    if (m.kind == Gym.Kind.COMPOUND && byDate[d]?.run?.hard == true && Gym.compoundAllowed(d, byDate) &&
                        (there == null || there.kind == Gym.Kind.ISO)) { found = Move(m, d, there); break }
                }
                d = d.plusDays(1)
            }
            if (found == null) { skipped += m; continue }
            moves += found
            taken[found.to] = Item(found.to, m.kind, m.lift, m.eventId)
        }
        return Result(moves, skipped)
    }

    // ---------------------------------------------------------------- texts

    private fun dayName(d: LocalDate) = d.dayOfWeek.name.lowercase(Locale.US).replaceFirstChar { it.uppercase() }
    private fun what(i: Item) = if (i.kind == Gym.Kind.COMPOUND) (i.lift?.label?.lowercase(Locale.US) ?: "compound") else "iso"

    /** "Monday's iso moved to Tuesday" (the notification). */
    fun text(m: Move): String = "${dayName(m.item.date)}'s ${what(m.item)} moved to ${dayName(m.to)}"

    /** The Fixed by Training Today title. */
    fun title(m: Move): String = text(m) + (if (m.replaces != null) " (replaces that day's iso)" else "")

    /** The notification body for several moves: one per line. */
    fun notificationText(moves: List<Move>): String = moves.joinToString("\n") { text(it) }
}
