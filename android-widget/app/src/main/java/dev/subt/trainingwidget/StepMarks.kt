package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONObject

/**
 * Step kinds you marked by hand on the workout page (long-press a step): warm-up, work, test, recovery or cool-down.
 * A mark beats both the plan and the guesses, is kept per activity id + step index ([WorkoutDetail.Step.index]) and the lap's start
 * (so it follows its lap when laps are joined, see [Spot]) in a small JSON in SharedPreferences, and lives on this phone. The step sheet's boxes can also fix the planned workout in intervals.icu or save a
 * library copy ([StepFix]); the mark itself is never sent.
 */
object StepMarks {
    private const val PREFS = "training_widget"
    private const val KEY = "step_marks_v1"

    /** The kinds the chooser offers (not [WorkoutDetail.Kind.OTHER]). */
    val CHOICES = listOf(WorkoutDetail.Kind.WARMUP, WorkoutDetail.Kind.WORK, WorkoutDetail.Kind.TEST, WorkoutDetail.Kind.RECOVERY, WorkoutDetail.Kind.COOLDOWN)

    /**
     * Where a mark sits: the step's number on the page ([index], 1-based) and, for marks made since lap merging came in, the stream
     * index the lap starts at ([start], intervals.icu's start_index). With [start] known the mark follows its lap when the lap list
     * changes (laps merged, intervals.icu splitting a lap again); stored as "3@1234", older marks as "3".
     */
    data class Spot(val index: Int, val start: Int? = null) {
        fun key(): String = if (start != null && start >= 0) "$index@$start" else index.toString()
        companion object {
            fun of(key: String): Spot? {
                val i = key.substringBefore('@').toIntOrNull() ?: return null
                val st = if (key.contains('@')) key.substringAfter('@').toIntOrNull() else null
                return Spot(i, st)
            }
        }
    }

    /** {"<activity id>": {"<step index>[@<start>]": "RECOVERY"}} → marks per activity, by spot. Anything unreadable is skipped. */
    fun parseSpots(json: String?): Map<String, Map<Spot, WorkoutDetail.Kind>> {
        val o = runCatching { JSONObject(json ?: return emptyMap()) }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, Map<Spot, WorkoutDetail.Kind>>()
        for (id in o.keys()) {
            val m = o.optJSONObject(id) ?: continue
            val marks = LinkedHashMap<Spot, WorkoutDetail.Kind>()
            for (k in m.keys()) {
                val spot = Spot.of(k) ?: continue
                val kind = CHOICES.firstOrNull { it.name == m.optString(k) } ?: continue
                marks[spot] = kind
            }
            if (marks.isNotEmpty()) out[id] = marks
        }
        return out
    }

    /** [parseSpots] by step number only (as stored when marked), for callers without the laps. */
    fun parse(json: String?): Map<String, Map<Int, WorkoutDetail.Kind>> =
        parseSpots(json).mapValues { (_, m) -> m.entries.associate { it.key.index to it.value } }

    fun toJsonSpots(all: Map<String, Map<Spot, WorkoutDetail.Kind>>): String {
        val o = JSONObject()
        for ((id, marks) in all) if (marks.isNotEmpty()) o.put(id, JSONObject().also { m -> for ((sp, k) in marks) m.put(sp.key(), k.name) })
        return o.toString()
    }

    fun toJson(all: Map<String, Map<Int, WorkoutDetail.Kind>>): String =
        toJsonSpots(all.mapValues { (_, m) -> m.entries.associate { Spot(it.key) to it.value } })

    /** [all] with step [index] of [id] marked [kind]; null clears the mark ("Automatic (from the plan)"). */
    fun with(all: Map<String, Map<Int, WorkoutDetail.Kind>>, id: String, index: Int, kind: WorkoutDetail.Kind?): Map<String, Map<Int, WorkoutDetail.Kind>> {
        val marks = (all[id] ?: emptyMap()).toMutableMap()
        if (kind == null) marks.remove(index) else marks[index] = kind
        val out = LinkedHashMap(all)
        if (marks.isEmpty()) out.remove(id) else out[id] = marks
        return out
    }

    /**
     * [all] with the lap at step [index] (starting at stream index [start], -1 when unknown) of [id] marked [kind], or cleared when
     * [kind] is null. An earlier mark on the same step number or the same lap start is replaced.
     */
    fun withSpot(all: Map<String, Map<Spot, WorkoutDetail.Kind>>, id: String, index: Int, start: Int, kind: WorkoutDetail.Kind?): Map<String, Map<Spot, WorkoutDetail.Kind>> {
        val st = start.takeIf { it >= 0 }
        val marks = (all[id] ?: emptyMap()).filterKeys { sp -> !(sp.index == index || (st != null && sp.start == st)) }.toMutableMap()
        if (kind != null) marks[Spot(index, st)] = kind
        val out = LinkedHashMap(all)
        if (marks.isEmpty()) out.remove(id) else out[id] = marks
        return out
    }

    /**
     * The marks of one activity as step numbers of the laps now: a mark with a lap start goes to the step whose lap starts there
     * ([starts]: each lap's start_index in order; dropped when no lap starts there any more), an older mark keeps its step number.
     * Without [starts] every mark keeps its step number.
     */
    fun resolve(marks: Map<Spot, WorkoutDetail.Kind>, starts: List<Int>?): Map<Int, WorkoutDetail.Kind> {
        val out = LinkedHashMap<Int, WorkoutDetail.Kind>()
        // step-number marks first, so a mark that follows its lap wins over an older one on the same step
        for ((sp, k) in marks) if (sp.start == null || starts == null) out[sp.index] = k
        if (starts != null) for ((sp, k) in marks) {
            val st = sp.start ?: continue
            val at = starts.indexOf(st)
            if (at >= 0) out[at + 1] = k
        }
        return out
    }

    /** Each lap's start_index in order, from a cached raw workout ("i" holds intervals.icu's intervals); null when unknown. */
    fun lapStarts(raw: JSONObject): List<Int>? {
        val a = raw.optJSONObject("i")?.optJSONArray("icu_intervals") ?: return null
        return (0 until a.length()).map { a.optJSONObject(it)?.optInt("start_index", -1) ?: -1 }
    }

    private fun stored(ctx: Context): String? = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)

    fun all(ctx: Context): Map<String, Map<Int, WorkoutDetail.Kind>> = parse(stored(ctx))

    /** The marks of one activity (empty when none), by the step number each was made on. */
    fun forActivity(ctx: Context, id: String): Map<Int, WorkoutDetail.Kind> = all(ctx)[id].orEmpty()

    /** The marks of the activity a cached raw workout ("a" holds its id) belongs to, placed on its laps as they are now ([resolve]). */
    fun forRaw(ctx: Context, raw: JSONObject): Map<Int, WorkoutDetail.Kind> {
        val id = raw.optJSONObject("a")?.optString("id").orEmpty()
        return resolve(parseSpots(stored(ctx))[id].orEmpty(), lapStarts(raw))
    }

    /** Marks step [index] of activity [id] as [kind], or clears the mark when [kind] is null. [start]: the lap's start_index (-1 unknown). */
    fun set(ctx: Context, id: String, index: Int, kind: WorkoutDetail.Kind?, start: Int = -1) {
        val next = withSpot(parseSpots(stored(ctx)), id, index, start, kind)
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, toJsonSpots(next)).apply()
    }
}
