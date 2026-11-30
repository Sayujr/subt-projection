package dev.subt.trainingwidget

import android.content.Context
import java.time.LocalDate

/** Where tapping a completed activity goes: gym sessions open the gym day, everything else the run / ride workout page. */
object GymRoute {
    private val CARDIO = listOf("run", "ride", "swim", "walk", "hike", "row", "ski", "skate", "bike")

    private fun unnamed(name: String, type: String) =
        name.isBlank() || name.equals("Activity", true) || name.equals("Intervals.icu Activity", true) || name.equals(type, true)

    /**
     * A gym session: weight-training type, a gym-style name (GymPlan.isGym), or an unnamed / placeholder activity on a day with a
     * Hevy workout that isn't clearly cardio.
     */
    fun isGymSession(name: String, type: String, date: String, hevyDays: Set<LocalDate>): Boolean {
        if (GymPlan.isGym(Workout(name, type, 0, 0, 0.0, WorkoutStatus.DONE))) return true
        val d = runCatching { LocalDate.parse(date.take(10)) }.getOrNull() ?: return false
        return d in hevyDays && unnamed(name, type) && CARDIO.none { type.contains(it, true) }
    }

    fun hevyDays(ctx: Context): Set<LocalDate> = runCatching { GymStore.hevyWorkouts(ctx).mapNotNull { it.date() }.toSet() }.getOrDefault(emptySet())

    /** Opens the gym detail for gym sessions, else the workout page. [date] is the activity's local date (yyyy-MM-dd). */
    fun open(ctx: Context, activityId: String, name: String, date: String, type: String = "") {
        val d = runCatching { LocalDate.parse(date.take(10)) }.getOrNull()
        if (d != null && isGymSession(name, type, date, hevyDays(ctx))) {
            DebugLog.decision(ctx, "tap $activityId '$name' ($type) on $date → gym detail")
            GymDetailActivity.open(ctx, d)
        } else WorkoutActivity.open(ctx, activityId, name)
    }

    fun open(ctx: Context, w: Workout) {
        val id = w.activityId ?: return
        open(ctx, id, w.name, w.date, w.type)
    }
}
