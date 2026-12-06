package dev.subt.trainingwidget

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Fixes gym sessions as they reach intervals.icu from Hevy ("Intervals.icu Activity", no type, 0 s, no load, not paired):
 * names them, sets type WeightTraining, Hevy's duration, the agreed load (5 isometric / 10 compound) when the load is zero,
 * a description with the session's ratings, and pairs them with that day's planned gym event. One gym activity per day.
 * Pure planning here; [GymSync] does the writes.
 */
object GymLink {
    const val ISO_LOAD = 5
    const val COMPOUND_LOAD = 10

    /** What to write onto one activity (null fields stay as they are). */
    data class Fix(
        val activityId: String, val date: LocalDate,
        val name: String? = null, val type: String? = null, val seconds: Int? = null, val load: Int? = null,
        val description: String? = null, val pairEventId: Long? = null,
        /** Hevy placeholder activities to delete (a real Garmin gym activity exists the same day). */
        val deleteIds: List<String> = emptyList(),
    ) {
        val empty get() = name == null && type == null && seconds == null && load == null && description == null && pairEventId == null && deleteIds.isEmpty()
        /** The fields to write onto [activityId] (API names); [withPair] false leaves the pairing out. */
        fun body(withPair: Boolean = true): org.json.JSONObject {
            val b = org.json.JSONObject()
            name?.let { b.put("name", it) }
            type?.let { b.put("type", it) }
            seconds?.let { b.put("moving_time", it); b.put("elapsed_time", it) }
            load?.let { b.put("icu_training_load", it) }
            description?.let { b.put("description", it) }
            if (withPair) pairEventId?.let { b.put("paired_event_id", it) }
            return b
        }
    }

    private val PLACEHOLDER = Regex("^(intervals\\.icu activity|activity|other|workout)?$", RegexOption.IGNORE_CASE)
    fun isPlaceholder(w: Workout) = PLACEHOLDER.matches(w.name.trim()) || w.name.trim().equals(w.type.trim(), true)
    private fun untyped(w: Workout) = w.type.isBlank() || w.type.equals("Other", true) || w.type.equals("Workout", true)
    private fun weights(w: Workout) = w.type.contains("Weight", true) || w.type.contains("Strength", true)
    /** What a Hevy sync leaves in intervals.icu: no type, a generic name, 0 s and no load. */
    fun isHevyPlaceholder(w: Workout) = untyped(w) && isPlaceholder(w) && w.seconds <= 0 && w.load <= 0
    /** A real gym session recorded by a watch (Garmin): weight-training type with moving time. */
    fun isRealGym(w: Workout) = weights(w) && w.seconds > 0

    /**
     * [acts]: completed activities (activityId set). [planned]: planned gym events (eventId set). [hevy]: Hevy workouts.
     * Activities already handled ([done] ids) are skipped.
     */
    fun plan(acts: List<Workout>, planned: List<Workout>, hevy: List<HevyWorkout>, done: Set<String>, zone: ZoneId = ZoneId.systemDefault()): List<Fix> {
        val out = ArrayList<Fix>()
        val hevyByDay = hevy.filter { it.start != null }.groupBy { it.date(zone)!! }
        val actsByDay = acts.filter { it.activityId != null && it.activityId !in done }.groupBy { runCatching { LocalDate.parse(it.date) }.getOrNull() }
        val days = (hevyByDay.keys + actsByDay.keys.filterNotNull()).toSortedSet()
        for (d in days) {
            val dayActs = actsByDay[d].orEmpty()
            val h = hevyByDay[d]?.maxByOrNull { dur(it) ?: 0 }
            // Garmin + Hevy: the watch's activity is the gym session. Keep its load as it is, pair it with the plan, describe it
            // only if it has no description, and remove the Hevy placeholder.
            val garmin = dayActs.firstOrNull { isRealGym(it) && it.eventId == null } ?: dayActs.firstOrNull { isRealGym(it) }
            val dupes = if (garmin != null && h != null) dayActs.filter { isHevyPlaceholder(it) && it.activityId != garmin.activityId } else emptyList()
            if (garmin != null && dupes.isNotEmpty()) {
                val ev = planned.firstOrNull { it.date == d.toString() && it.eventId != null && it.status != WorkoutStatus.DONE }
                out += Fix(
                    activityId = garmin.activityId!!, date = d,
                    name = if (isPlaceholder(garmin)) ((hevyLift(h) ?: ev?.name?.let { Gym.liftOfEventName(it) })?.eventName ?: Gym.ISO_NAME) else null,
                    description = if (!garmin.hasDescription) h?.let { describe(it) } else null,
                    pairEventId = if (garmin.eventId == null) ev?.eventId else null,
                    deleteIds = dupes.map { it.activityId!! },
                )
                continue
            }
            // The day's gym activity: a weight-training one, else a placeholder near the Hevy start time
            val act = dayActs.firstOrNull { weights(it) && it.eventId == null }
                ?: dayActs.firstOrNull { weights(it) }
                ?: if (h != null) dayActs.filter { untyped(it) && isPlaceholder(it) }.minByOrNull { minutesApart(it, h, zone) }
                    ?.takeIf { minutesApart(it, h, zone) <= 90 } else null
            act ?: continue
            val ev = planned.firstOrNull { it.date == d.toString() && it.eventId != null && it.status != WorkoutStatus.DONE }
            // named after what Hevy logged (a squat session is a compound whatever the plan said), else the plan's lift
            val lift = hevyLift(h) ?: ev?.name?.let { Gym.liftOfEventName(it) }
            val compound = lift != null
            out += Fix(
                activityId = act.activityId!!, date = d,
                name = if (isPlaceholder(act)) (lift?.eventName ?: Gym.ISO_NAME) else null,
                type = if (untyped(act)) "WeightTraining" else null,
                seconds = if (act.seconds <= 0) h?.let { dur(it) } else null,
                load = if (act.load <= 0) (if (compound) COMPOUND_LOAD else ISO_LOAD) else null,
                description = if (isPlaceholder(act) || untyped(act)) h?.let { describe(it) } else null,
                pairEventId = if (act.eventId == null) ev?.eventId else null,
            )
        }
        return out.filter { !it.empty }
    }

    /** The compound lift Hevy actually logged (work sets of squat / deadlift / press / bench), else null: what the session is named after. */
    fun hevyLift(h: HevyWorkout?): Gym.Lift? = h?.exercises
        ?.mapNotNull { e -> Gym.liftOfExercise(e.title)?.let { l -> l to e.logs.count { !it.warmup } } }
        ?.filter { it.second > 0 }?.maxByOrNull { it.second }?.first

    /**
     * Activities named "Gym · Isometric" (by the app, from the plan) on days whose Hevy session has compound work sets: renamed to the lift.
     * The load stays intervals.icu's own (heart-rate load when Hevy sent heart rate); only the app's own manual activities ([appMade]),
     * which have no heart rate, get the compound load instead of the isometric one.
     */
    fun renames(acts: List<Workout>, hevy: List<HevyWorkout>, appMade: Set<String> = emptySet(), zone: ZoneId = ZoneId.systemDefault()): List<Fix> {
        val hevyByDay = hevy.filter { it.start != null }.groupBy { it.date(zone)!! }
        return acts.filter { it.activityId != null && !isStravaId(it.activityId) && it.status == WorkoutStatus.DONE && Gym.isIsoEventName(it.name) }.mapNotNull { a ->
            val d = runCatching { LocalDate.parse(a.date) }.getOrNull() ?: return@mapNotNull null
            val lift = hevyByDay[d]?.mapNotNull { hevyLift(it) }?.firstOrNull() ?: return@mapNotNull null
            Fix(a.activityId!!, d, name = lift.eventName, load = if (a.activityId in appMade && a.load == ISO_LOAD) COMPOUND_LOAD else null)
        }
    }

    private fun dur(h: HevyWorkout): Int? = if (h.start != null && h.end != null) Duration.between(h.start, h.end).seconds.toInt().takeIf { it > 0 } else null

    private fun minutesApart(w: Workout, h: HevyWorkout, zone: ZoneId): Long {
        val s = w.startLocal?.let { runCatching { LocalDateTime.parse(it.take(19)) }.getOrNull() } ?: return 0
        val hs = h.start?.atZone(zone)?.toLocalDateTime() ?: return 0
        return abs(Duration.between(s, hs).toMinutes())
    }

    /** Plain-text session summary for the activity description (one line per exercise, Garmin-friendly). */
    fun describe(h: HevyWorkout): String {
        val lines = mutableListOf("${h.title} · from Hevy · rated by Training Today")
        for (e in h.exercises) {
            val logs = e.logs
            val lift = Gym.liftOfExercise(e.title)
            val j = if (lift != null) Gym.judge(logs, 8.0, 10.0, null, null, false) else Gym.judge(logs, Gym.ACC_LO, Gym.ACC_HI, null, null, true)
            val work = logs.filter { !it.warmup && (lift != null || it.reps > 1) }
            val sets = work.groupBy { it.weightLb.roundToInt() }.entries.joinToString(", ") { (w, ss) -> "$w lb ×" + ss.joinToString("/") { "${it.reps}" } }
            val mark = when (j.verdict) { Gym.Verdict.GREEN -> "✓"; Gym.Verdict.AMBER -> if ((j.avgRpe ?: 0.0) > (if (lift != null) 10.0 else Gym.ACC_HI)) "hard" else "easy"; Gym.Verdict.RED -> "too hard"; Gym.Verdict.NONE -> "" }
            val rpe = if (j.avgRpe != null) " · RPE ${fmt(j.avgRpe)}/${fmt(j.maxRpe!!)}${if (j.anyAssumed) "*" else ""}" else ""
            val holds = if (j.holds > 0) " · ${j.holds} hold${if (j.holds > 1) "s" else ""}" else ""
            lines += "${e.title.take(28)}: ${sets.ifBlank { "—" }}$rpe$holds $mark".trim()
        }
        lines += "RPE avg/max · * not logged, 7 assumed"
        return lines.joinToString("\n")
    }

    // ---------------------------------------------------------------- Strava gym activities (read-only in intervals.icu)

    /** intervals.icu's own activities have ids like "i215874417"; Strava ones are plain numbers and can't be edited through the API. */
    fun isStravaId(id: String?) = id != null && id.isNotEmpty() && id.all { it.isDigit() }

    private fun gymish(w: Workout) = weights(w) || (untyped(w) && isPlaceholder(w))

    /** A Strava gym activity with real data (duration and a load, i.e. Hevy's session with heart rate): the actual workout, kept as it is. */
    fun realStrava(w: Workout) = isStravaId(w.activityId) && gymish(w) && w.seconds > 0 && w.load > 0

    /**
     * App-made manual gym activities ([made]: activity id → date) that duplicate a real Strava gym activity the same day: the ids to remove.
     */
    fun duplicateManuals(acts: List<Workout>, made: Map<String, String>): List<String> {
        // any gym activity the app didn't make, with real data (duration and a load): Hevy's own sync with heart rate, Garmin, or Strava
        // Hevy sends every session to Strava with heart rate, and intervals.icu imports it with its own heart-rate load; the API shows it
        // only as an empty stub, but it is the real session. So: a Strava gym activity, or any other gym activity with data, that the app didn't make.
        val realDays = acts.filter { it.status == WorkoutStatus.DONE && it.activityId != null && it.activityId !in made.keys &&
            ((isStravaId(it.activityId) && gymish(it)) || ((weights(it) || GymPlan.isGym(it)) && it.seconds > 0 && it.load > 0)) }.map { it.date }.toSet()
        return made.filter { (_, d) -> d in realDays }.keys.toList()
    }

    /** An intervals.icu activity (editable) that already is the day's gym session. */
    private fun editableGym(w: Workout) = w.activityId != null && !isStravaId(w.activityId) && (weights(w) || GymPlan.isGym(w))

    /** A manual intervals.icu activity to create for a Hevy day whose only gym activity is a read-only Strava one. */
    data class Manual(
        val date: LocalDate, val name: String, val startLocal: String, val seconds: Int, val load: Int, val description: String,
        val pairEventId: Long?, val stravaIds: List<String>,
    )

    /**
     * Hevy days where the only gym activity is a Strava placeholder (read-only through the API): the manual activity to create, with
     * Hevy's start and duration, the agreed load (5 isometric / 10 compound), the ratings description and the plan event to pair with.
     * Days in [doneDays] (yyyy-MM-dd) and days that already have an editable gym activity get nothing.
     */
    fun planManual(acts: List<Workout>, planned: List<Workout>, hevy: List<HevyWorkout>, doneDays: Set<String>, zone: ZoneId = ZoneId.systemDefault(),
                   now: java.time.Instant = java.time.Instant.now()): List<Manual> {
        val out = ArrayList<Manual>()
        val hevyByDay = hevy.filter { it.start != null }.groupBy { it.date(zone)!! }
        for ((d, hs) in hevyByDay.toSortedMap()) {
            if (d.toString() in doneDays) continue
            val h = hs.maxByOrNull { dur(it) ?: 0 } ?: continue
            // give the real session time to arrive (Hevy's sync with heart rate): never add a copy within 3 hours of the workout's end
            if ((h.end ?: h.start)!!.plusSeconds(3 * 3600).isAfter(now)) continue
            val dayActs = acts.filter { it.date == d.toString() && it.activityId != null && it.status == WorkoutStatus.DONE }
            if (dayActs.any { editableGym(it) }) continue
            // the actual workout already arrived with good data (duration, heart-rate load): nothing to add
            if (dayActs.any { realStrava(it) }) continue
            val strava = dayActs.filter { isStravaId(it.activityId) && gymish(it) }
            if (strava.isEmpty()) continue
            val ev = planned.firstOrNull { it.date == d.toString() && it.eventId != null && it.status != WorkoutStatus.DONE }
            val lift = hevyLift(h) ?: ev?.name?.let { Gym.liftOfEventName(it) }
            val start = h.start!!.atZone(zone).toLocalDateTime().withNano(0).toString()
            out += Manual(d, lift?.eventName ?: Gym.ISO_NAME, start, dur(h) ?: 45 * 60, if (lift != null) COMPOUND_LOAD else ISO_LOAD,
                describe(h), ev?.eventId, strava.map { it.activityId!! })
        }
        return out
    }

    /** [list] without the Strava gym placeholders on days that have an editable gym activity (the app's own manual one). */
    fun hideStravaStubs(list: List<Workout>): List<Workout> {
        val days = list.filter { it.status == WorkoutStatus.DONE && editableGym(it) }.map { it.date }.toSet()
        if (days.isEmpty()) return list
        return list.filterNot { it.status == WorkoutStatus.DONE && isStravaId(it.activityId) && it.date in days && gymish(it) && !realStrava(it) }
    }

    /**
     * A Strava gym stub (the real Hevy session, which the API shows empty) gets its name and duration from that day's Hevy workout, so the
     * lists read "Gym · Compound · Squat · 31m" instead of "Intervals.icu Activity · 0m". Its load isn't readable through the API (it counts in
     * Fitness all the same) and stays 0.
     */
    fun fillStravaFromHevy(list: List<Workout>, hevy: List<HevyWorkout>, zone: ZoneId = ZoneId.systemDefault()): List<Workout> {
        if (hevy.isEmpty()) return list
        val byDay = hevy.filter { it.start != null }.groupBy { it.date(zone)!!.toString() }
        return list.map { w ->
            val h = if (w.status == WorkoutStatus.DONE && isStravaId(w.activityId) && gymish(w)) byDay[w.date]?.maxByOrNull { dur(it) ?: 0 } else null
            if (h == null) w else w.copy(name = hevyLift(h)?.eventName ?: Gym.ISO_NAME, type = "WeightTraining", seconds = if (w.seconds > 0) w.seconds else dur(h) ?: 0)
        }
    }

    fun hideStravaStubs(s: Snapshot): Snapshot = s.copy(workouts = hideStravaStubs(s.workouts), week = hideStravaStubs(s.week))

    private fun fmt(d: Double) = if (d == Math.floor(d)) d.toInt().toString() else String.format(Locale.US, "%.1f", d)
}
