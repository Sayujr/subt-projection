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
 * names them, sets type WeightTraining, Hevy's duration, the planned event's load when intervals.icu has the load at zero (no heart rate),
 * a description with the session's ratings, and pairs them with that day's planned gym event. One gym activity per day.
 * Pure planning here; [GymSync] does the writes.
 */
object GymLink {
    /** The app's copy of a Strava gym session only ticks off the planned session: the load is on the Strava one (heart rate). */
    const val COPY_LOAD = 0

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

    private val PLACEHOLDER = Regex("^(intervals\\.icu activity|activity|activity \\(est\\.\\)|other|workout)?$", RegexOption.IGNORE_CASE)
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
    fun plan(acts: List<Workout>, planned: List<Workout>, hevy: List<HevyWorkout>, done: Set<String>, zone: ZoneId = ZoneId.systemDefault(),
             copies: Set<String> = emptySet()): List<Fix> {
        val out = ArrayList<Fix>()
        val hevyByDay = hevy.filter { it.start != null }.groupBy { it.date(zone)!! }
        // the app's copies of Strava sessions are never given a load (or anything else) here
        val actsByDay = acts.filter { it.activityId != null && it.activityId !in done && it.activityId !in copies }.groupBy { runCatching { LocalDate.parse(it.date) }.getOrNull() }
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
            out += Fix(
                activityId = act.activityId!!, date = d,
                name = if (isPlaceholder(act)) (lift?.eventName ?: Gym.ISO_NAME) else null,
                type = if (untyped(act)) "WeightTraining" else null,
                seconds = if (act.seconds <= 0) h?.let { dur(it) } else null,
                // intervals.icu has the session at load 0 (no heart rate): the planned event's own load goes on it, never an app-assumed number
                load = if (act.load <= 0) ev?.let { maxOf(it.plannedLoad, it.load) }?.takeIf { it > 0 } else null,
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
     * The load is never changed: intervals.icu's own heart-rate load, or 0 on the app's copies. ([appMade] is no longer used.)
     */
    fun renames(acts: List<Workout>, hevy: List<HevyWorkout>, appMade: Set<String> = emptySet(), zone: ZoneId = ZoneId.systemDefault()): List<Fix> {
        val hevyByDay = hevy.filter { it.start != null }.groupBy { it.date(zone)!! }
        return acts.filter { it.activityId != null && !isStravaId(it.activityId) && it.status == WorkoutStatus.DONE && Gym.isIsoEventName(it.name) }.mapNotNull { a ->
            val d = runCatching { LocalDate.parse(a.date) }.getOrNull() ?: return@mapNotNull null
            val lift = hevyByDay[d]?.mapNotNull { hevyLift(it) }?.firstOrNull() ?: return@mapNotNull null
            Fix(a.activityId!!, d, name = lift.eventName)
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

    /** The sport a Strava stub counts as in intervals.icu (the API shows it without a type): a gym session is WeightTraining. */
    fun stubType(w: Workout): String = if (gymish(w)) "WeightTraining" else w.type

    /** A Strava gym activity with real data (duration and a load, i.e. Hevy's session with heart rate): the actual workout, kept as it is. */
    fun realStrava(w: Workout) = isStravaId(w.activityId) && gymish(w) && w.seconds > 0 && w.load > 0

    /**
     * The app's copies of Strava gym sessions in [all]: an editable gym activity that starts at the same second as a Strava gym activity
     * (the copy takes Hevy's start time, as Strava does), or a typed-in one that day (a copy linked to its plan shows the plan's start here). The Strava one is the real session with intervals.icu's heart-rate load; the copy
     * only ticks off the planned session, so its load stays [COPY_LOAD].
     */
    fun copies(all: List<Workout>): Set<String> {
        val strava = all.filter { it.status == WorkoutStatus.DONE && isStravaId(it.activityId) && gymish(it) }
        if (strava.isEmpty()) return emptySet()
        val stravaStarts = strava.mapNotNull { it.startLocal?.take(19) }.toSet()
        val stravaDays = strava.map { it.date }.toSet()
        return all.filter { it.status == WorkoutStatus.DONE && it.activityId != null && !isStravaId(it.activityId) && (weights(it) || GymPlan.isGym(it)) &&
            (it.startLocal?.take(19) in stravaStarts || it.manual && it.date in stravaDays) }.mapNotNull { it.activityId }.toSet()
    }

    /**
     * intervals.icu's load for the Strava gym sessions of [date]: what its daily total holds beyond the visible activities, put on the
     * Strava stubs by [LoadTotals.reconcile] (the API shows those empty). 0 when the Hevy session reached it without heart rate.
     */
    fun stravaGymLoad(items: List<Workout>, date: String): Int =
        items.filter { it.date == date && it.status == WorkoutStatus.DONE && isStravaId(it.activityId) && gymish(it) }.sumOf { it.load }

    /** Whether the day's Strava gym session has arrived (time on it) or the day is over, so a missing load really means no heart rate. */
    fun stravaGymSynced(items: List<Workout>, date: String, today: String): Boolean =
        date < today || items.any { it.date == date && it.status == WorkoutStatus.DONE && isStravaId(it.activityId) && gymish(it) && it.seconds > 0 }

    /**
     * What load the app's copy of a Strava gym session should carry, or null to leave it. intervals.icu's load stands: when the Strava
     * session has a load ([stravaLoad] ≥ 1, its heart-rate load) the copy must be [COPY_LOAD] or the session counts twice, so a load on it
     * (an old one, or a planned load put there before the heart rate arrived) is taken off. Only when the Strava session has no load
     * (the Hevy session came without heart rate, so intervals.icu has it at 0) does the copy take the planned event's load, once the
     * session has synced ([synced]); a load already on the copy is then left alone, so a planned load put there earlier stays.
     */
    fun copyLoadDecision(copyLoad: Int, plannedLoad: Int, stravaLoad: Int, synced: Boolean): Int? = when {
        stravaLoad >= 1 -> if (copyLoad != COPY_LOAD) COPY_LOAD else null
        synced && copyLoad <= 0 && plannedLoad > 0 -> plannedLoad
        else -> null
    }

    /** An intervals.icu activity (editable) that already is the day's gym session. */
    private fun editableGym(w: Workout) = w.activityId != null && !isStravaId(w.activityId) && (weights(w) || GymPlan.isGym(w))

    /** Notice: a gym session came without heart rate, so it has no load. */
    const val NO_LOAD_ID = 122

    /**
     * Hidden (Strava) gym sessions of the last 3 finished days without a load, with the load their plan had. Not on a day that has another gym
     * activity (that one carries the load).
     */
    fun noLoad(acts: List<Workout>, planned: List<Workout>, today: LocalDate): List<Pair<Workout, Int>> = acts.mapNotNull { w ->
        if (w.status != WorkoutStatus.DONE || !isStravaId(w.activityId) || !gymish(w) || w.load > 0 || w.seconds <= 0) return@mapNotNull null
        if (w.date >= today.toString() || w.date < today.minusDays(3).toString()) return@mapNotNull null
        if (acts.any { it.date == w.date && it.status == WorkoutStatus.DONE && editableGym(it) }) return@mapNotNull null
        val plan = w.plannedLoad.takeIf { it > 0 } ?: planned.firstOrNull { it.date == w.date && it.eventId != null }?.let { maxOf(it.plannedLoad, it.load) } ?: 0
        if (plan > 0) w to plan else null
    }

    /** Whether hidden activity [w] is the Hevy workout started at [hevy]: Strava keeps Hevy's start to the second (any time zone). */
    fun sameStart(w: Workout, hevy: java.time.Instant): Boolean {
        val s = w.startLocal?.let { runCatching { LocalDateTime.parse(it.take(19)) }.getOrNull() } ?: return false
        val d = s.toEpochSecond(java.time.ZoneOffset.UTC) - hevy.epochSecond
        if (abs(d) > 15 * 3600) return false
        val r = Math.floorMod(d, 900L)   // time zones differ by whole quarters of an hour
        return minOf(r, 900L - r) <= 2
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
        val oldest = byDay.keys.minOrNull()
        val copyDays = list.filter { it.status == WorkoutStatus.DONE && editableGym(it) }.map { it.date }.toSet()
        val gymDays = list.filter { it.status != WorkoutStatus.DONE && GymPlan.isGym(it) || it.eventId != null && GymPlan.isGym(it) }.map { it.date }.toSet()
        return list.map { w ->
            val stub = w.status == WorkoutStatus.DONE && isStravaId(w.activityId) && gymish(w)
            // more than one hidden session that day: each takes the Hevy workout that started with it
            val alone = stub && list.count { it.date == w.date && it.status == WorkoutStatus.DONE && isStravaId(it.activityId) && gymish(it) } == 1
            val h = if (!stub) null else byDay[w.date]?.let { hs -> hs.firstOrNull { it.start != null && sameStart(w, it.start) } ?: if (alone) hs.maxByOrNull { dur(it) ?: 0 } else null }
            if (h == null && stub && (weights(w) || w.date in gymDays) && isBlank(w, oldest, copyDays)) w.copy(name = BLANK_NAME, type = "WeightTraining")
            else if (h == null) w else w.copy(name = hevyLift(h)?.eventName ?: Gym.ISO_NAME, type = "WeightTraining", seconds = if (w.seconds > 0) w.seconds else dur(h) ?: 0)
        }
    }

    const val BLANK_NAME = "Gym logged but empty: no Hevy workout. Done?"

    /**
     * A gym stub with no time, no Hevy workout that day (within the days the Hevy cache covers) and no app copy: logged, but nothing
     * shows it was done. Display only; nothing is changed or deleted.
     */
    fun isBlank(w: Workout, hevyOldest: String?, copyDays: Set<String>): Boolean =
        w.seconds <= 0 && hevyOldest != null && w.date >= hevyOldest && w.date !in copyDays

    fun hideStravaStubs(s: Snapshot): Snapshot = s.copy(workouts = hideStravaStubs(s.workouts), week = hideStravaStubs(s.week))

    /**
     * The app's copy of a Strava gym session and its real Strava twin are one session: one row, counted once. The row is the copy (its
     * activityId opens the detail with the Hevy description, its eventId keeps the plan link) with the Strava twin's heart-rate load
     * (never the copy's 0 or the plan's) and the name of what was done. A watch's own recording (Garmin) of the session wins: its load stays. One gym activity per day: a day's editable gym rows pair with its
     * real Strava gym rows in order. Display and counting only; LoadTotals has already given the stub its load, so totals are unchanged.
     * Apply after [fillStravaFromHevy].
     */
    fun mergeTwins(list: List<Workout>): List<Workout> {
        val removed = HashSet<Int>()
        val replaced = HashMap<Int, Workout>()
        val done = list.indices.filter { list[it].status == WorkoutStatus.DONE }
        for ((_, idx) in done.groupBy { list[it].date }) {
            val copies = idx.filter { editableGym(list[it]) }
            val stravas = idx.filter { realStrava(list[it]) }
            for (k in 0 until minOf(copies.size, stravas.size)) {
                val c = list[copies[k]]; val s = list[stravas[k]]
                // a row that starts at its own time (not a planned event's) must start with the Strava one, within [TWIN_MIN] minutes
                val cs = c.startLocal?.take(19); val ss = s.startLocal?.take(19)
                if (c.eventId == null && !c.manual && cs != null && ss != null && apartMin(cs, ss) > TWIN_MIN) continue
                val copy = c.manual || cs != null && cs == ss
                val load = if (copy || c.load <= 0) s.load else c.load
                // the copy's own name is what was done; a row still named after the plan takes the Strava twin's (Hevy's) name
                val name = if (c.eventId != null && !isPlaceholder(s)) s.name else c.name
                replaced[copies[k]] = c.copy(name = name, type = c.type.ifBlank { s.type }, seconds = if (c.seconds > 0) c.seconds else s.seconds, load = load)
                removed += stravas[k]
            }
        }
        if (removed.isEmpty()) return list
        return list.indices.filter { it !in removed }.map { replaced[it] ?: list[it] }
    }

    /** A watch and Hevy started for the same session: at most this far apart. */
    private const val TWIN_MIN = 10
    private fun apartMin(a: String, b: String): Long =
        runCatching { abs(Duration.between(LocalDateTime.parse(a), LocalDateTime.parse(b)).toMinutes()) }.getOrDefault(Long.MAX_VALUE)

    fun mergeTwins(s: Snapshot): Snapshot = s.copy(workouts = mergeTwins(s.workouts), week = mergeTwins(s.week))

    private fun fmt(d: Double) = if (d == Math.floor(d)) d.toInt().toString() else String.format(Locale.US, "%.1f", d)
}
