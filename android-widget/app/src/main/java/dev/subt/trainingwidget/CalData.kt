package dev.subt.trainingwidget

import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/**
 * The calendar (a small intervals.icu inside the app), pure: weeks of planned and done workouts, notes, wellness and intervals.icu's own
 * week rows. Every number shown is intervals.icu's as fetched (load, time, distance, Fitness / Fatigue / Form, ramp, compliance, zones).
 */
object CalData {
    data class Item(
        val date: LocalDate, val name: String, val type: String, val done: Boolean, val seconds: Int, val load: Int?, val distanceM: Double?,
        val eventId: Long?, val activityId: String?, val compliance: Double?, val doc: JSONObject?, val description: String?,
        val startLocal: String?, val avgHr: Double?, val avgW: Double?, val speed: Double?, val rpe: Int?,
        /** A planned run's steps with their targets in watts / bpm ([ExpDist.encode]); [doc] stays as the event has it, as it is what gets copied. */
        val targets: String? = null,
    ) {
        val isRun get() = type.contains("Run", ignoreCase = true)
        fun toWorkout() = Workout(name, type, seconds, load ?: 0, distanceM ?: 0.0, if (done) WorkoutStatus.DONE else WorkoutStatus.PLANNED, date.toString(),
            plannedLoad = if (done) 0 else load ?: 0, activityId = activityId, eventId = eventId, startLocal = startLocal, plannedSeconds = if (done) 0 else seconds, stepTargets = targets)
    }

    data class Note(val date: LocalDate, val name: String, val text: String, val eventId: Long?)

    data class Well(val date: LocalDate, val sleepSec: Int?, val rhr: Int?, val steps: Int?, val hrv: Double?, val ctl: Double?, val atl: Double?, val ramp: Double?)

    data class WeekSum(
        val monday: LocalDate, val timeSec: Int?, val load: Int?, val ramp: Double?, val distanceM: Double?, val fitness: Double?, val fatigue: Double?,
        val formPts: Double?, val zones: List<Int>, val elevation: Double?, val calories: Double?,
    )

    data class Day(val date: LocalDate, val items: List<Item>, val notes: List<Note>, val well: Well?) {
        val load: Int get() = items.filter { it.done }.sumOf { it.load ?: 0 }
    }

    data class Week(val monday: LocalDate, val days: List<Day>, val sum: WeekSum?) {
        /** Load still planned (not done) this week, from the events' own load. */
        val plannedLoad: Int get() = days.sumOf { d -> d.items.filter { !it.done }.sumOf { it.load ?: 0 } }
    }

    fun monday(d: LocalDate): LocalDate = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    private fun JSONObject.num(k: String): Double? = if (has(k) && !isNull(k)) optDouble(k).takeUnless { it.isNaN() } else null
    private fun JSONObject.str(k: String): String? = if (has(k) && !isNull(k)) optString(k).takeIf { it.isNotBlank() } else null
    private fun date(o: JSONObject): LocalDate? = runCatching { LocalDate.parse(o.optString("start_date_local").take(10)) }.getOrNull()

    fun event(o: JSONObject): Item? {
        val d = date(o) ?: return null
        return Item(d, o.str("name") ?: o.optString("type"), o.optString("type"), false, (o.num("moving_time") ?: 0.0).toInt(), o.num("icu_training_load")?.toInt(),
            o.num("distance"), o.optLong("id").takeIf { it > 0 }, null, null, o.optJSONObject("workout_doc"), o.str("description"), o.str("start_date_local"),
            null, null, null, null)
    }

    fun activity(o: JSONObject): Item? {
        val d = date(o) ?: return null
        // Strava copies come back from intervals.icu with no type, name or time (Strava's API terms): nothing to show
        if (o.str("type") == null) return null
        return Item(d, o.str("name") ?: o.optString("type"), o.optString("type"), true, (o.num("moving_time") ?: 0.0).toInt(), o.num("icu_training_load")?.toInt(),
            o.num("distance"), o.num("paired_event_id")?.toLong()?.takeIf { it > 0 }, o.str("id"), o.num("compliance"), null, o.str("description"),
            o.str("start_date_local"), o.num("average_heartrate"), o.num("icu_average_watts"), o.num("average_speed"), o.num("icu_rpe")?.toInt())
    }

    /** Main run first (the longest run), then the other runs, then everything else by length. */
    /** A day's order: the main run (the run with the most load, then time), then any double run, then bike, then gym, then the rest. */
    fun rank(it: Item): Int = when {
        it.isRun -> 0
        it.type.contains("Ride", true) || it.type.contains("Bike", true) || it.type.contains("Cycl", true) -> 1
        it.type.contains("Weight", true) || it.type.contains("Strength", true) || it.type.contains("Gym", true) -> 2
        else -> 3
    }
    /** Walks and gym never take the main spot on a day; they fold into "+N more". */
    fun foldAlways(it: Item): Boolean = it.type.contains("Walk", true) || it.type.contains("Hike", true) || rank(it) == 2

    /** The day's tiles: a done main run alone (full width); planned, the main run and the next planned item; the rest fold. */
    fun shown(items: List<Item>): List<Item> {
        val main = items.firstOrNull { it.isRun } ?: items.firstOrNull { !foldAlways(it) } ?: return emptyList()
        if (main.done) return listOf(main)
        val second = items.firstOrNull { it !== main && !it.done }
        return listOfNotNull(main, second)
    }

    /** "Gym 13m, Walk 9m" for the folded line. */
    fun kindWord(it: Item): String = when {
        it.isRun -> "Run"; rank(it) == 1 -> "Bike"; rank(it) == 2 -> "Gym"
        it.type.contains("Walk", true) -> "Walk"; it.type.contains("Hike", true) -> "Hike"
        else -> it.type.ifBlank { it.name }
    }

    fun order(items: List<Item>): List<Item> = items.sortedWith(compareBy<Item> { rank(it) }.thenByDescending { it.load ?: 0 }.thenByDescending { it.seconds })

    fun well(o: JSONObject): Well? {
        val d = runCatching { LocalDate.parse(o.optString("id")) }.getOrNull() ?: return null
        return Well(d, o.num("sleepSecs")?.toInt(), o.num("restingHR")?.toInt(), o.num("steps")?.toInt(), o.num("hrv"), o.num("ctl"), o.num("atl"), o.num("rampRate"))
    }

    /** Of the rows for one week, the one with the most time (several can come back for the same Monday). */
    fun weekSum(rows: List<JSONObject>, monday: LocalDate): WeekSum? {
        val o = rows.filter { it.optString("date").take(10) == monday.toString() }.maxByOrNull { it.num("time") ?: it.num("moving_time") ?: 0.0 } ?: return null
        val z = o.optJSONArray("timeInZones")?.let { a -> (0 until a.length()).map { a.optInt(it) } } ?: emptyList()
        return WeekSum(monday, (o.num("time") ?: o.num("moving_time"))?.toInt(), o.num("training_load")?.toInt(), o.num("rampRate"), o.num("distance"),
            o.num("fitness"), o.num("fatigue"), o.num("form"), z, o.num("total_elevation_gain"), o.num("calories"))
    }

    /** Puts the [targets] (event id → [ExpDist.encode]) on the planned runs. */
    fun withTargets(weeks: List<Week>, targets: Map<Long, String>): List<Week> = if (targets.isEmpty()) weeks else weeks.map { w -> w.copy(days = w.days.map { d ->
        d.copy(items = d.items.map { i -> if (i.done || !i.isRun) i else targets[i.eventId]?.let { t -> i.copy(targets = t) } ?: i }) }) }

    /** Builds the weeks [mondays] from raw intervals.icu data. A planned event paired to a done activity shows once, as done. */
    fun build(mondays: List<LocalDate>, events: List<JSONObject>, acts: List<JSONObject>, wellness: List<JSONObject>, summary: List<JSONObject>): List<Week> {
        val done = acts.mapNotNull { activity(it) }
        val paired = done.mapNotNull { it.eventId }.toSet()
        val planned = events.filter { it.optString("category") == "WORKOUT" || it.optString("category").startsWith("RACE") }
            .mapNotNull { event(it) }.filter { it.eventId !in paired }
        val notes = events.filter { it.optString("category") == "NOTE" }.mapNotNull { o ->
            date(o)?.let { Note(it, o.str("name") ?: "Note", o.str("description") ?: "", o.optLong("id").takeIf { id -> id > 0 }) }
        }
        val wells = wellness.mapNotNull { well(it) }.associateBy { it.date }
        val byDate = (done + planned).groupBy { it.date }
        val notesBy = notes.groupBy { it.date }
        return mondays.sortedDescending().map { m ->
            val days = (6 downTo 0).map { i -> val d = m.plusDays(i.toLong()); Day(d, order(byDate[d].orEmpty()), notesBy[d].orEmpty(), wells[d]) }
            Week(m, days, weekSum(summary, m))
        }
    }

    /** Compliance colour, as a verdict: on plan (80–120 %), off a little (50–80 or 120–150 %), off a lot. */
    fun complianceTone(pct: Double?): Int = when {
        pct == null -> 0
        pct in 80.0..120.0 -> 1
        pct in 50.0..150.0 -> 2
        else -> 3
    }
}
