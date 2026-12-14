package dev.subt.trainingwidget

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import kotlin.math.exp

/** The load-impact line: today's load, and Sunday's Form and Fitness against the plan. Plain JUnit, no Android. */
class LoadImpactTest {
    private val kc = 1 - exp(-1.0 / 42)
    private val k7 = 1 - exp(-1.0 / 7)
    private val today = LocalDate.of(2026, 12, 9)   // a Wednesday; Sunday is 13 Dec

    @After fun reset() { FormCalc.percent = false }

    private fun planned(name: String, load: Int, d: LocalDate) =
        Workout(name, "Run", 3600, load, 10000.0, WorkoutStatus.PLANNED, d.toString(), eventId = 1)

    private fun snap(loads: Map<Int, Double>, items: List<Workout>): Snapshot {
        var c = 50.0; var a = 50.0
        val before = (60 downTo 1).map { Day(today.minusDays(it.toLong()).toString(), 50.0, 50.0) }
        val t = loads[0] ?: 0.0
        c += (t - c) * kc; a += (t - a) * k7
        val days = before + Day(today.toString(), c, a)
        val proj = (1..30).map { i ->
            val l = loads[i] ?: 50.0
            c += (l - c) * kc; a += (l - a) * k7
            Day(today.plusDays(i.toLong()).toString(), c, a)
        }
        return Snapshot(0, today.toString(), days, emptyList(), items, 0, emptyList(), proj)
    }

    private val s get() = snap(mapOf(0 to 40.0, 1 to 60.0), listOf(planned("Easy", 40, today), planned("SubT", 60, today.plusDays(1))))

    @Test fun exitIsSundayOrToday() {
        assertEquals(LocalDate.of(2026, 12, 13), LoadImpact.exitDay(today))
        assertEquals(LocalDate.of(2026, 12, 13), LoadImpact.exitDay(LocalDate.of(2026, 12, 13)))
    }

    @Test fun addedRunRaisesTodayAndTheExit() {
        val i = LoadImpact.compute(s, today, LoadImpact.add(today, 22.0))
        assertEquals(22.0, i.todayDelta, 1e-9)
        val e = i.exit!!
        assertTrue(e.fitAfter > e.fitBefore)
        assertTrue(e.formAfter < e.formBefore)
        // one day of 22 load, four more days of Fitness decay: 22 * kc * (1-kc)^4
        assertEquals(22 * kc * Math.pow(1 - kc, 4.0), e.fitAfter - e.fitBefore, 1e-6)
    }

    @Test fun skipLowersAndNothingChangesWithoutChanges() {
        val skip = LoadImpact.compute(s, today, LoadImpact.add(today, -40.0))
        assertEquals(-40.0, skip.todayDelta, 1e-9)
        assertTrue(skip.exit!!.fitAfter < skip.exit!!.fitBefore)
        val none = LoadImpact.compute(s, today, LoadImpact.Plan(emptyList()))
        assertEquals(none.exit!!.fitBefore, none.exit!!.fitAfter, 1e-9)
        assertEquals(none.exit!!.formBefore, none.exit!!.formAfter, 1e-9)
    }

    @Test fun moveToLaterDayLeavesTodayAlone() {
        val p = LoadImpact.Plan(listOf(LoadImpact.Change(today, -40.0), LoadImpact.Change(today.plusDays(2), 40.0)))
        val i = LoadImpact.compute(s, today, p)
        assertEquals(-40.0, i.todayDelta, 1e-9)
        assertEquals(listOf(today.plusDays(2) to 40.0), i.later)
        // changes after the exit day or before today don't count
        val q = LoadImpact.compute(s, today, LoadImpact.Plan(listOf(LoadImpact.Change(today.minusDays(1), 30.0), LoadImpact.Change(today.plusDays(7), 30.0))))
        assertEquals(0.0, q.todayDelta, 1e-9)
        assertTrue(q.later.isEmpty())
        assertEquals(q.exit!!.fitBefore, q.exit!!.fitAfter, 1e-9)
    }

    @Test fun sportFactorScalesFitness() {
        val half = s.copy(loadFactors = mapOf("WeightTraining" to LoadFactors.F(0.5, 0.5)))
        val full = LoadImpact.compute(half, today, LoadImpact.add(today, 20.0, "Run")).exit!!
        val gym = LoadImpact.compute(half, today, LoadImpact.add(today, 20.0, "WeightTraining")).exit!!
        assertEquals((full.fitAfter - full.fitBefore) / 2, gym.fitAfter - gym.fitBefore, 1e-6)
    }

    @Test fun textShowsActualValuesWithChangeInBrackets() {
        val i = LoadImpact.compute(s, today, LoadImpact.add(today, 22.0, approx = true))
        val t = LoadImpact.text(i, pct = true)
        assertTrue(t, t.startsWith("Load today 62 (≈+22) · Sun: Form "))
        assertTrue(t, t.contains("% (−") || t.contains("% (0)") || t.contains("% (+"))
        assertTrue(t, Regex("""Fitness \d+\.\d \([+−]\d+\.\d\)""").containsMatchIn(t))
        val same = LoadImpact.text(LoadImpact.compute(s, today, LoadImpact.Plan(emptyList())), pct = false)
        assertTrue(same, same.contains("Form ") && same.contains("(0)") && same.contains("(0.0)"))
        assertTrue(same, same.startsWith("Load today 40 (0)"))
    }

    @Test fun laterDayChangeAndNoSnapshot() {
        val t = LoadImpact.line(s, today, LoadImpact.add(today.plusDays(1), 22.0), pct = false)
        assertTrue(t, t.startsWith("Load today 40 (0 · +22 Thu)"))
        assertEquals("+22 load today", LoadImpact.line(null, today, LoadImpact.add(today, 22.0)))
        assertNotNull(LoadImpact.skip(planned("x", 0, today)))
        assertTrue(LoadImpact.skip(planned("x", 0, today)).changes.isEmpty())
        assertEquals(-60.0, LoadImpact.skip(planned("SubT", 60, today.plusDays(1))).changes.single().load, 1e-9)
    }

    @Test fun bikeLoadIsNeverOverestimated() {
        assertEquals(5.0, LoadImpact.rideLoad(20), 0.0)    // intervals.icu plans 6 for 10'x2
        assertEquals(7.0, LoadImpact.rideLoad(30), 0.0)    // and 8 for 15'x2
        assertEquals(15.0, LoadImpact.rideLoad(60), 0.0)
    }
}
