package dev.subt.trainingwidget

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExpDistTest {
    private fun laps(w: Double, v: Double, n: Int = 6, sec: Int = 180) = List(n) { ExpDist.Lap(sec, v, w, 140.0) }
    private val doc = JSONObject("""{"steps":[{"duration":900,"_power":{"start":180,"end":220}},
        {"reps":4,"steps":[{"duration":360,"_power":{"start":290,"end":310}},{"duration":60,"text":"Rest"}]},
        {"duration":600,"_power":{"start":180,"end":220}}]}""")

    @Test fun addsEachStepAtItsOwnSpeed() {
        val t = ExpDist.targets(doc)
        assertEquals(10, t.size)
        val r = ExpDist.of(t, laps(200.0, 2.5) + laps(300.0, 4.0))!!
        assertEquals(1500 * 2.5 + 4 * 360 * 4.0, r.metres, 0.01)
        assertEquals(listOf(1, 4, 1), r.rows.map { it.count })
        assertEquals("4 × 6m at 290–310 W", ExpDist.rowText(r.rows[1]))
        assertEquals("~5.9 mi (9.5 km)", ExpDist.both(r.metres))
    }

    @Test fun textFormKeepsEverything() = ExpDist.targets(doc).let { assertEquals(it, ExpDist.decode(ExpDist.encode(it))) }

    @Test fun noNumberWithoutEnoughRunningNearATarget() {
        assertNull(ExpDist.of(ExpDist.targets(doc), laps(200.0, 2.5) + laps(300.0, 4.0, n = 4)))
        assertNull(ExpDist.of(emptyList(), laps(200.0, 2.5)))
        // an unknown step that isn't a rest gives no total
        assertNull(ExpDist.of(listOf(ExpDist.Target(600, 0.0, 190.0, 210.0, null, null), ExpDist.Target(600, 0.0, null, null, null, null)), laps(200.0, 2.5)))
    }

    @Test fun heartRateStepsNeedThreeLongLaps() {
        val t = listOf(ExpDist.Target(3600, 0.0, null, null, 120.0, 130.0))
        assertNull(ExpDist.of(t, List(2) { ExpDist.Lap(900, 2.4, null, 125.0) }))
        assertEquals(8640.0, ExpDist.of(t, List(3) { ExpDist.Lap(900, 2.4, null, 125.0) })!!.metres, 0.01)
    }

    @Test fun saysWhereTheTurnFalls() {
        val l = laps(200.0, 2.5) + laps(300.0, 4.0)
        assertEquals("Just after rep 2 of 4", ExpDist.turnText(ExpDist.of(ExpDist.targets(JSONObject("""{"steps":[{"duration":600,"_power":{"start":180,"end":220}},
            {"reps":4,"steps":[{"duration":360,"_power":{"start":290,"end":310}},{"duration":60,"_power":{"start":180,"end":220}}]},
            {"duration":600,"_power":{"start":180,"end":220}}]}""")), l)!!))
        assertNull(ExpDist.turnText(ExpDist.of(listOf(ExpDist.Target(3600, 0.0, 180.0, 220.0, null, null)), l)!!))
    }

    @Test fun weekKeepsIntervalsDistanceAndFillsTheRest() {
        val t = java.time.LocalDate.of(2026, 6, 3)
        fun run(d: Int, m: Double) = Workout("Easy", "Run", 3600, 30, m, WorkoutStatus.PLANNED, t.plusDays(d.toLong()).toString())
        val a = WeekMetrics.aggregate(WeekMetrics.Metric.DIST, listOf(run(0, 9000.0), run(1, 0.0)), emptyList(), t, t.plusDays(3), t) { 8000.0 }
        assertEquals(9000.0, a.todo[0], 0.1); assertEquals(8000.0, a.todo[1], 0.1)
        assertTrue(a.planKnown[1])
    }

    @Test fun subtBySundayAddsWhatIsStillPlanned() {
        val t = java.time.LocalDate.of(2026, 6, 3)
        val w = Workout("6'x5 SubT", "Run", 3600, 60, 0.0, WorkoutStatus.PLANNED, t.plusDays(1).toString())
        val (s, pct) = WeekMetrics.subtBySunday(listOf(w), 1800.0, 7200.0, t)!!
        assertEquals(3600.0, s, 1.0); assertEquals(33.3, pct, 0.1)
        assertNull(WeekMetrics.subtBySunday(listOf(w.copy(name = "60m Easy")), 1800.0, 7200.0, t))
    }
}
