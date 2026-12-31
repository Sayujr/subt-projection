package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/**
 * The two rules every offer of a second run follows: none on a travel day, and at most one double in a Monday to Sunday week. Counted over
 * the whole week (done and still planned), and checked again on the calendar just before a double is written.
 */
object Doubles {
    const val TRAVEL = "No doubles while you travel"
    const val WEEK = "That week already has its one double"

    /** A second run shorter than this (a jog before a time trial recorded by itself) doesn't make a day a double. */
    private const val MIN_SECONDS = 15 * 60
    private val NAME = Regex("""\((double|2nd)\)""", RegexOption.IGNORE_CASE)

    fun monday(d: LocalDate): LocalDate = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /** One run of a day: [counts] is false for a planned run whose day has passed without it (it can't be the week's double any more). */
    class Run(val date: LocalDate, val name: String, val seconds: Int, val counts: Boolean)

    /** The days that have a double: two runs, or one that is named as a double. Pure. */
    fun days(runs: List<Run>): Set<LocalDate> = runs.filter { it.counts }.groupBy { it.date }
        .filter { (_, l) -> l.any { NAME.containsMatchIn(it.name) } || l.count { it.seconds <= 0 || it.seconds >= MIN_SECONDS } >= 2 }.keys

    fun ofWorkouts(list: List<Workout>, today: LocalDate, without: Long? = null): Set<LocalDate> = days(list.mapNotNull { w ->
        val d = runCatching { LocalDate.parse(w.date) }.getOrNull() ?: return@mapNotNull null
        if (!w.type.contains("Run", true) || w.status == WorkoutStatus.RACE || (without != null && w.eventId == without)) null
        else Run(d, w.name, w.seconds, w.status == WorkoutStatus.DONE || !d.isBefore(today))
    })

    /** Doubles the app knows of: this week and the days after, and the ones planned further ahead. */
    fun of(s: Snapshot, today: LocalDate, without: Long? = null): Set<LocalDate> {
        val near = (s.week + s.ahead).distinctBy { listOf(it.date, it.name, it.eventId, it.activityId) }
        val skip = without?.let { id -> near.firstOrNull { it.eventId == id }?.date }
        return ofWorkouts(near, today, without) + s.doubles.filter { it.date != skip }.mapNotNull { runCatching { LocalDate.parse(it.date) }.getOrNull() }
    }

    /** The week of [d] has a double, on a day other than [except]. Pure. */
    fun weekTaken(d: LocalDate, doubles: Set<LocalDate>, except: LocalDate? = null): Boolean = doubles.any { it != except && monday(it) == monday(d) }

    /** Why a second run can't be offered on [d]; null when it can. [without]: a session that is being replaced. [except]: a day that doesn't count. */
    fun blocked(ctx: Context, d: LocalDate, without: Long? = null, except: LocalDate? = null): String? {
        if (TravelStore.isTravelling(ctx, d)) return TRAVEL
        val s = Prefs.snapshot(ctx) ?: return null
        return if (weekTaken(d, of(s, LocalDate.now(), without), except)) WEEK else null
    }

    /** The same from the calendar itself: [events] are the week's events as intervals.icu has them now. Pure. */
    fun taken(events: List<JSONObject>, d: LocalDate, today: LocalDate, without: Long? = null, except: LocalDate? = null): Boolean =
        weekTaken(d, days(events.mapNotNull { o ->
            val day = runCatching { LocalDate.parse(o.optString("start_date_local").take(10)) }.getOrNull() ?: return@mapNotNull null
            if (o.optString("category") != "WORKOUT" || !o.optString("type").contains("Run", true) || (without != null && o.optLong("id") == without)) null
            else Run(day, o.optString("name"), o.optInt("moving_time"), !day.isBefore(today) || !o.isNull("paired_activity_id"))
        }), except)

    /** Reads the week of [d] from intervals.icu just before a double is written there; throws when it isn't allowed any more. */
    fun check(ctx: Context, api: IcuApi, d: LocalDate, without: Long? = null, except: LocalDate? = null) {
        if (TravelStore.isTravelling(ctx, d)) throw IllegalStateException(TRAVEL)
        val mon = monday(d)
        if (taken(api.fetchBuildEvents(mon, mon.plusDays(6)), d, LocalDate.now(), without, except)) throw IllegalStateException(WEEK)
    }
}
