package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/**
 * intervals.icu's own Load and time for done days. The activity list can't be summed for that: Strava-sourced sessions come back
 * from the API as empty stubs (no load, no time) although intervals.icu counts them. Its athlete-summary gives the day (or week) totals
 * its calendar shows; whatever the visible activities don't account for is put on the Strava stubs of that day, or shown as "Other".
 */
object LoadTotals {
    /** Load and moving time (s) of a day or week as intervals.icu reports it. */
    data class Tot(val load: Int, val secs: Int)

    const val OTHER_NAME = "Other (Strava)"

    fun mondayOf(date: String): String =
        runCatching { LocalDate.parse(date).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).toString() }.getOrDefault(date)

    /**
     * [items] with the done sessions of each bucket in [totals] brought up to intervals.icu's total. [bucketOf] maps a date to its key in
     * [totals] (the date itself for daily totals, the Monday for weekly ones). The shortfall goes onto that bucket's load-less Strava
     * sessions (split evenly); with none, onto a new "Other" session on the bucket's first date. A bucket whose visible sessions already
     * reach intervals.icu's total is left alone.
     */
    fun reconcile(items: List<Workout>, totals: Map<String, Tot>, bucketOf: (String) -> String = { it }): List<Workout> {
        if (totals.isEmpty()) return items
        val out = items.toMutableList()
        val extra = mutableListOf<Workout>()
        for ((key, tot) in totals) {
            val idx = out.indices.filter { out[it].status == WorkoutStatus.DONE && bucketOf(out[it].date) == key }
            val dl = tot.load - idx.sumOf { out[it].load }
            val ds = tot.secs - idx.sumOf { out[it].seconds }
            val stubs = idx.filter { GymLink.isStravaId(out[it].activityId) && out[it].load <= 0 }
            // A Strava stub's time is a stand-in (e.g. Hevy's duration): it gives way to intervals.icu's day total either way.
            if (dl < 1 && ds < 60 && (stubs.isEmpty() || ds == 0)) continue
            if (stubs.isNotEmpty()) {
                val n = stubs.size
                stubs.forEachIndexed { k, i ->
                    val addL = if (dl > 0) dl / n + (if (k == 0) dl % n else 0) else 0
                    val addS = ds / n + (if (k == 0) ds % n else 0)
                    out[i] = out[i].copy(load = out[i].load + addL, seconds = maxOf(0, out[i].seconds + addS))
                }
            } else if (dl >= 1 || ds >= 60) {
                val date = idx.map { out[it].date }.minOrNull() ?: key
                extra += Workout(OTHER_NAME, "", maxOf(0, ds), maxOf(0, dl), 0.0, WorkoutStatus.DONE, date)
            }
        }
        return (out + extra).sortedBy { it.date }
    }

    /** Sum of the done sessions' load in [items] (one per week, say), as the Week header shows it. */
    fun doneLoad(items: List<Workout>): Int = items.filter { it.status == WorkoutStatus.DONE }.sumOf { it.load }
}
