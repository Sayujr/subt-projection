package dev.subt.trainingwidget

import android.content.Context
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * "Back to where I was" after a trip: the first day intervals.icu's projection of your plan has Fitness back at what it was the evening
 * before the trip. Its numbers only, nothing worked out here.
 */
object FitnessBack {
    /** [on]: the day the plan gets there; null when it doesn't within the plan, then [best] is the highest it reaches. */
    data class Back(val was: Double, val wasOn: LocalDate, val on: LocalDate?, val best: Double, val until: LocalDate)

    /** Shown until this long after the trip's last day. */
    const val KEEP_DAYS = 56L

    private fun r1(v: Double) = (v * 10).roundToInt()
    private fun d(s: String) = runCatching { LocalDate.parse(s) }.getOrNull()

    /** Null before the trip, without the numbers, once Fitness is back, or [KEEP_DAYS] after the trip. */
    fun of(s: Snapshot, tripStart: LocalDate, tripEnd: LocalDate? = null): Back? {
        val today = d(s.today) ?: return null
        if (today.isBefore(tripStart) || (tripEnd != null && today.isAfter(tripEnd.plusDays(KEEP_DAYS)))) return null
        val on = tripStart.minusDays(1)
        val was = s.days.firstOrNull { it.date == on.toString() }?.ctl ?: return null
        // back already, on any day since the trip's first dip
        val since = s.days.filter { x -> d(x.date)?.let { !it.isBefore(tripStart) } == true }.sortedBy { it.date }.dropWhile { r1(it.ctl) >= r1(was) }
        if (since.isEmpty() || since.any { r1(it.ctl) >= r1(was) }) return null
        val ahead = s.proj.filter { x -> d(x.date)?.isAfter(today) == true }.sortedBy { it.date }
        if (ahead.isEmpty()) return null
        return Back(was, on, ahead.firstOrNull { r1(it.ctl) >= r1(was) }?.let { d(it.date) }, ahead.maxOf { it.ctl }, d(ahead.last().date)!!)
    }

    fun of(ctx: Context, s: Snapshot): Back? = TravelStore.trip(ctx)?.takeIf { it.stops.isNotEmpty() }?.let { of(s, it.start, it.end) }

    private fun f1(v: Double) = String.format(Locale.US, "%.1f", v)
    private fun day(d: LocalDate) = d.format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH))

    fun line(b: Back): String =
        if (b.on != null) "Fitness back to ${f1(b.was)}, as before the trip: ${day(b.on)} on your plan"
        else "Fitness was ${f1(b.was)} before the trip; your plan reaches ${f1(b.best)} by ${day(b.until)}"
}
