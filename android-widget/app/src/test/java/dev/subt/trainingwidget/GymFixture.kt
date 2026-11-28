package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Made-up gym data for the screenshots: a calendar with runs and old-style "Gym#1" events, and Hevy workouts for the last weeks. */
object GymFixture {
    private val zone = ZoneId.systemDefault()

    private fun set(type: String, lb: Double, reps: Int, rpe: Double?) =
        JSONObject().put("type", type).put("weight_kg", lb / Gym.KG_TO_LB).put("reps", reps).apply { if (rpe != null) put("rpe", rpe) }

    private fun ex(title: String, tid: String, sets: List<JSONObject>) =
        JSONObject().put("title", title).put("exercise_template_id", tid).put("sets", JSONArray(sets))

    private fun workout(id: String, title: String, day: LocalDate, exercises: List<JSONObject>): JSONObject {
        val start: Instant = day.atTime(12, 30).atZone(zone).toInstant()
        return JSONObject().put("id", id).put("title", title).put("start_time", start.toString()).put("end_time", start.plusSeconds(24 * 60).toString())
            .put("exercises", JSONArray(exercises))
    }

    /** Modelled on real logs: RPE often missing, holds are 1 rep at a lower weight than the work sets. */
    private fun iso(i: Int) = listOf(
        ex("Leg Extension (Machine)", "t-le", listOf(set("normal", 175.0 + i, 8, 8.0), set("normal", 172.0, 10, 8.5), set("normal", 125.0, 1, null))),
        ex("Seated Leg Curl (Machine)", "t-lc", listOf(set("normal", 165.0, 12, null), set("normal", 175.0, 10, null), set("normal", 130.0, 1, null))),
        ex("Seated Shoulder Press (Machine)", "t-sp", listOf(set("normal", 100.0, 12, null), set("normal", 100.0, 12, null))),
        ex("Chest Press (Machine)", "t-cp", listOf(set("normal", 85.0, 12, null), set("normal", 85.0, 12, null))),
        ex("Seated Cable Row - Bar Grip", "t-row", listOf(set("normal", 110.0, 12, null), set("normal", 120.0, 12, null))),
        ex("Standing Calf Raise (Machine)", "t-calf2", listOf(set("normal", 240.0, 12, 8.0))),
    )

    fun seed(ctx: Context) {
        val today = LocalDate.now()
        val items = ArrayList<Workout>()
        var n = 1000L
        for (k in -120..190) {
            val d = today.plusDays(k.toLong())
            val ds = d.toString()
            val past = k < 0
            val st = if (past) WorkoutStatus.DONE else WorkoutStatus.PLANNED
            val (name, secs) = when (d.dayOfWeek) {
                DayOfWeek.TUESDAY, DayOfWeek.SATURDAY -> "3x10' SubT" to 4200
                DayOfWeek.THURSDAY -> "5K TT" to 2400
                DayOfWeek.SUNDAY -> "Long run 26 km" to 7800
                else -> "60m Easy" to 3600
            }
            items += Workout(name, "Run", secs, 60, 10000.0, st, ds, plannedLoad = 60, activityId = if (past) "r$k" else null, eventId = n++, startLocal = "${ds}T07:00:00")
            if (d.dayOfWeek in listOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY, DayOfWeek.TUESDAY)) {
                items += Workout("Gym#1", "WeightTraining", 1500, if (past && k % 3 == 0) 0 else 30, 0.0, st, ds, plannedLoad = 30,
                    activityId = if (past) "g$k" else null, eventId = n++, startLocal = "${ds}T12:30:00")
            }
        }
        GymStore.saveItems(ctx, items)
        val arr = JSONArray()
        val lifts = listOf(Gym.Lift.SQUAT, Gym.Lift.DEADLIFT, Gym.Lift.SQUAT, Gym.Lift.PRESS, Gym.Lift.SQUAT, Gym.Lift.DEADLIFT)
        var li = 0
        for (k in 1..70) {
            val d = today.minusDays(k.toLong())
            if (d.dayOfWeek == DayOfWeek.TUESDAY && k % 9 in 1..6 || (k == 5)) {
                val l = lifts[li++ % lifts.size]
                val (title, tid, w) = when (l) {
                    Gym.Lift.SQUAT -> Triple("Squat (Barbell)", "t-sq", 145.0)
                    Gym.Lift.DEADLIFT -> Triple("Deadlift (Barbell)", "t-dl", 175.0)
                    Gym.Lift.PRESS -> Triple("Seated Overhead Press (Barbell)", "t-oh", 80.0)
                    Gym.Lift.BENCH -> Triple("Bench Press (Barbell)", "t-bp", 120.0)
                }
                arr.put(workout("w$k", "Compound", d, listOf(
                    ex(title, tid, listOf(set("warmup", 95.0, 5, 7.0), set("warmup", w * 0.8, 3, 7.0), set("normal", w, 5, 8.0), set("normal", w, 5, 8.5), set("normal", w + 5, 5, 8.0))),
                    ex("Seated Calf Raise (Machine)", "t-calf", listOf(set("normal", 180.0, 15, 7.5), set("normal", 180.0, 15, 8.0))),
                    ex("Pallof Press", "t-pal", listOf(set("normal", 30.0, 10, 6.5), set("normal", 30.0, 10, 7.0))),
                )))
            } else if (d.dayOfWeek in listOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY) && k < 40) {
                arr.put(workout("i$k", "Isometrics", d, iso(k % 3)))
            }
        }
        GymStore.saveHevy(ctx, arr)
    }
}
