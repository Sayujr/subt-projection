package dev.subt.trainingwidget

import org.json.JSONObject

/** Which fields of an intervals.icu event are written back when a deleted event is re-created (pure, so it can be tested). */
object EventFields {
    /**
     * Every writable field of an event. Not in this list on purpose: id, athlete_id, uid, created / updated, paired_activity_id and the
     * values intervals.icu works out itself (icu_ctl, icu_atl, icu_intensity, …).
     */
    val WRITABLE = listOf(
        "category", "type", "sub_type", "start_date_local", "end_date_local", "name", "description", "moving_time", "workout_doc",
        "icu_training_load", "distance", "indoor", "color", "target", "carbs_per_hour", "tags", "hide_from_athlete", "show_as_note",
        "show_on_ctl_line", "athlete_cannot_edit", "for_week", "load_target", "time_target", "distance_target", "external_id", "not_on_fitness_chart",
    )

    /** The body of the POST that re-creates [o]: all writable fields that were present and not null. */
    fun restoreBody(o: JSONObject): JSONObject {
        val body = JSONObject()
        for (k in WRITABLE) if (o.has(k) && !o.isNull(k)) body.put(k, o.get(k))
        return body
    }
}

/** How long an undo record stays valid: 7 days (not only until midnight). */
object UndoWindow {
    const val DAYS = 7L

    fun valid(day: String, today: java.time.LocalDate = java.time.LocalDate.now()): Boolean =
        runCatching { !java.time.LocalDate.parse(day).isBefore(today.minusDays(DAYS)) }.getOrDefault(false)
}
