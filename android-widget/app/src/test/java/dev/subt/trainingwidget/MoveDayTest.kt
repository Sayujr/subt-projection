package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MoveDayTest {
    private val fri = LocalDate.of(2026, 3, 13)
    private fun w(name: String, d: LocalDate, sec: Int = 2400, type: String = "Run", st: WorkoutStatus = WorkoutStatus.PLANNED, load: Int = 26) =
        Workout(name, type, sec, load, 0.0, st, d.toString(), plannedLoad = load, eventId = 7L)

    @Test fun checksEachDay() {
        val double = w("Easy run (double)", fri)
        val plan = mapOf(
            fri.plusDays(1) to listOf(w("Long run 1h50", fri.plusDays(1), 6600, load = 92)),
            fri.plusDays(3) to listOf(w("SubT 3x10", fri.plusDays(3), 4200, load = 64)),
            fri.plusDays(5) to listOf(w("Race 10k", fri.plusDays(5), 2400, st = WorkoutStatus.RACE)),
        )
        val o = MoveDay.options(double, fri, plan).associateBy { it.date }
        assertEquals(7, o.size)
        assertTrue(o.getValue(fri.plusDays(1)).note.contains("long run"))
        assertEquals(MoveDay.Tone.GOOD, o.getValue(fri.plusDays(2)).tone)
        assertEquals(MoveDay.Tone.BAD, o.getValue(fri.plusDays(3)).tone)
        assertTrue(o.getValue(fri.plusDays(5)).blocked)
        assertTrue(o.getValue(fri.plusDays(4)).note.contains("before a race"))
        assertTrue(o.getValue(fri.plusDays(3)).note.contains("next week"))
        assertEquals(92, o.getValue(fri.plusDays(1)).dayLoad)
    }

    @Test fun gymOnEasyDayIsFine() {
        val gym = w("Gym · Isometric", fri, 1200, "WeightTraining", load = 5)
        val plan = mapOf(fri.plusDays(1) to listOf(w("Easy 45m", fri.plusDays(1))))
        assertEquals(MoveDay.Tone.GOOD, MoveDay.options(gym, fri, plan).first().tone)
    }
}
