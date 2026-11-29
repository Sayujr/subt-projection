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
    ) {
        val empty get() = name == null && type == null && seconds == null && load == null && description == null && pairEventId == null
    }

    private val PLACEHOLDER = Regex("^(intervals\\.icu activity|activity|other|workout)?$", RegexOption.IGNORE_CASE)
    fun isPlaceholder(w: Workout) = PLACEHOLDER.matches(w.name.trim()) || w.name.trim().equals(w.type.trim(), true)
    private fun untyped(w: Workout) = w.type.isBlank() || w.type.equals("Other", true) || w.type.equals("Workout", true)
    private fun weights(w: Workout) = w.type.contains("Weight", true) || w.type.contains("Strength", true)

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
            // The day's gym activity: a weight-training one, else a placeholder near the Hevy start time
            val act = dayActs.firstOrNull { weights(it) && it.eventId == null }
                ?: dayActs.firstOrNull { weights(it) }
                ?: if (h != null) dayActs.filter { untyped(it) && isPlaceholder(it) }.minByOrNull { minutesApart(it, h, zone) }
                    ?.takeIf { minutesApart(it, h, zone) <= 90 } else null
            act ?: continue
            val ev = planned.firstOrNull { it.date == d.toString() && it.eventId != null && it.status != WorkoutStatus.DONE }
            val lift = ev?.name?.let { Gym.liftOfEventName(it) }   // compound only on the plan's compound days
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

    private fun fmt(d: Double) = if (d == Math.floor(d)) d.toInt().toString() else String.format(Locale.US, "%.1f", d)
}
