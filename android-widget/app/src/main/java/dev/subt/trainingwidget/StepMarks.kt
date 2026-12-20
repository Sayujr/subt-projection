package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONObject

/**
 * Step kinds you marked by hand on the workout page (long-press a step): warm-up, work, test, recovery or cool-down.
 * A mark beats both the plan and the guesses, is kept per activity id + step index ([WorkoutDetail.Step.index]) in a small JSON
 * in SharedPreferences, and lives on this phone. The step sheet's boxes can also fix the planned workout in intervals.icu or save a
 * library copy ([StepFix]); the mark itself is never sent.
 */
object StepMarks {
    private const val PREFS = "training_widget"
    private const val KEY = "step_marks_v1"

    /** The kinds the chooser offers (not [WorkoutDetail.Kind.OTHER]). */
    val CHOICES = listOf(WorkoutDetail.Kind.WARMUP, WorkoutDetail.Kind.WORK, WorkoutDetail.Kind.TEST, WorkoutDetail.Kind.RECOVERY, WorkoutDetail.Kind.COOLDOWN)

    /** {"<activity id>": {"<step index>": "RECOVERY"}} → marks per activity. Anything unreadable is skipped. */
    fun parse(json: String?): Map<String, Map<Int, WorkoutDetail.Kind>> {
        val o = runCatching { JSONObject(json ?: return emptyMap()) }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, Map<Int, WorkoutDetail.Kind>>()
        for (id in o.keys()) {
            val m = o.optJSONObject(id) ?: continue
            val marks = LinkedHashMap<Int, WorkoutDetail.Kind>()
            for (k in m.keys()) {
                val idx = k.toIntOrNull() ?: continue
                val kind = CHOICES.firstOrNull { it.name == m.optString(k) } ?: continue
                marks[idx] = kind
            }
            if (marks.isNotEmpty()) out[id] = marks
        }
        return out
    }

    fun toJson(all: Map<String, Map<Int, WorkoutDetail.Kind>>): String {
        val o = JSONObject()
        for ((id, marks) in all) if (marks.isNotEmpty()) o.put(id, JSONObject().also { m -> for ((i, k) in marks) m.put(i.toString(), k.name) })
        return o.toString()
    }

    /** [all] with step [index] of [id] marked [kind]; null clears the mark ("Automatic (from the plan)"). */
    fun with(all: Map<String, Map<Int, WorkoutDetail.Kind>>, id: String, index: Int, kind: WorkoutDetail.Kind?): Map<String, Map<Int, WorkoutDetail.Kind>> {
        val marks = (all[id] ?: emptyMap()).toMutableMap()
        if (kind == null) marks.remove(index) else marks[index] = kind
        val out = LinkedHashMap(all)
        if (marks.isEmpty()) out.remove(id) else out[id] = marks
        return out
    }

    fun all(ctx: Context): Map<String, Map<Int, WorkoutDetail.Kind>> =
        parse(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null))

    /** The marks of one activity (empty when none). */
    fun forActivity(ctx: Context, id: String): Map<Int, WorkoutDetail.Kind> = all(ctx)[id].orEmpty()

    /** The marks of the activity a cached raw workout ("a" holds its id) belongs to. */
    fun forRaw(ctx: Context, raw: JSONObject): Map<Int, WorkoutDetail.Kind> = forActivity(ctx, raw.optJSONObject("a")?.optString("id").orEmpty())

    /** Marks step [index] of activity [id] as [kind], or clears the mark when [kind] is null. */
    fun set(ctx: Context, id: String, index: Int, kind: WorkoutDetail.Kind?) {
        val next = with(all(ctx), id, index, kind)
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, toJson(next)).apply()
    }
}
