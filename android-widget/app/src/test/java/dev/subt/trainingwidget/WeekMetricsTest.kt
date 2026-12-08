package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

/** Week-screen Time and Distance charts: time and km per band per day, planned totals, unknown planned distance (pure). */
class WeekMetricsTest {
    private val mon = LocalDate.of(2026, 11, 30)
    private val sun = mon.plusDays(6)
    private val today = mon.plusDays(3) // Thursday

    private fun run(id: String, date: String, catSec: List<Double>, catM: List<Double>) = Zones.Run(
        id, date, "run", catSec.sum().toInt(), catM.sum(), false, false, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
        catSec = catSec, catM = catM,
    )

    private fun done(day: Int, type: String, sec: Int, m: Double, id: String?, plannedSec: Int = 0, plannedM: Double? = null, event: Long? = null) =
        Workout("w", type, sec, 50, m, WorkoutStatus.DONE, mon.plusDays(day.toLong()).toString(), activityId = id, eventId = event,
            plannedSeconds = plannedSec, plannedDistanceM = plannedM)

    private fun planned(day: Int, type: String, sec: Int, m: Double) =
        Workout("p", type, sec, 50, m, WorkoutStatus.PLANNED, mon.plusDays(day.toLong()).toString(), eventId = 9, plannedSeconds = sec, plannedDistanceM = m.takeIf { it > 0 })

    @Test fun timePerBandUsesBandSecondsAndTheRemainderIsOther() {
        val items = listOf(done(0, "Run", 3600, 10000.0, "a"), done(0, "WeightTraining", 1800, 0.0, "g"))
        val runs = listOf(run("a", items[0].date, listOf(1800.0, 900.0, 600.0, 0.0), listOf(5000.0, 2500.0, 2000.0, 0.0)))
        val a = WeekMetrics.aggregate(WeekMetrics.Metric.TIME, items, runs, mon, sun, today)
        // gym is left out of the Time chart: runs only
        assertEquals(listOf(1800.0, 900.0, 600.0, 300.0), a.parts[0].toList())
        assertEquals(3600.0, a.done, 0.0)
        assertTrue(a.anyZoned)
        assertEquals(0.0, a.parts[1].sum(), 0.0)
    }

    @Test fun distanceCountsRunsOnlyAndGymHasNone() {
        val items = listOf(done(1, "Run", 3000, 8000.0, "a"), done(1, "WeightTraining", 1800, 0.0, "g"), done(1, "Ride", 3600, 20000.0, "b"))
        val runs = listOf(run("a", items[0].date, listOf(1500.0, 0.0, 1200.0, 0.0), listOf(4000.0, 0.0, 3500.0, 0.0)))
        val a = WeekMetrics.aggregate(WeekMetrics.Metric.DIST, items, runs, mon, sun, today)
        assertEquals(listOf(4000.0, 0.0, 3500.0, 500.0), a.parts[1].toList())
        assertEquals(8000.0, a.done, 0.0)
    }

    @Test fun runWithoutBandDataIsAllOtherAndNothingZonedMeansPlainBars() {
        val items = listOf(done(2, "Run", 2400, 6000.0, "x"))
        val a = WeekMetrics.aggregate(WeekMetrics.Metric.DIST, items, emptyList(), mon, sun, today)
        assertEquals(listOf(0.0, 0.0, 0.0, 6000.0), a.parts[2].toList())
        assertFalse(a.anyZoned)
    }

    @Test fun plannedTimeIsTheEventDurationAndHeaderPercentCoversPastDaysOnly() {
        val items = listOf(
            done(0, "Run", 3000, 9000.0, "a", plannedSec = 3600, plannedM = 10000.0, event = 1),
            planned(1, "Run", 1800, 5000.0).copy(date = mon.plusDays(1).toString()), // missed (before Thursday)
            planned(5, "Run", 3600, 12000.0), // still to do
        )
        val a = WeekMetrics.aggregate(WeekMetrics.Metric.TIME, items, emptyList(), mon, sun, today)
        assertEquals(3600.0, a.planned[0], 0.0)
        assertEquals(1800.0, a.missed[1], 0.0)
        assertEquals(3600.0, a.todo[5], 0.0)
        assertEquals(5400.0, a.planPast, 0.0)
        assertEquals(3000.0, a.donePast, 0.0)
    }

    @Test fun unknownPlannedDistanceGivesNoPlannedBox() {
        val items = listOf(
            done(0, "Run", 3000, 9000.0, "a", plannedSec = 3000, plannedM = null, event = 1),
            planned(5, "Run", 3600, 0.0), // planned run without a distance: nothing to draw
        )
        val a = WeekMetrics.aggregate(WeekMetrics.Metric.DIST, items, emptyList(), mon, sun, today)
        assertFalse(a.planKnown[0])
        assertFalse(a.planKnown[5])
        assertEquals(0.0, a.todo[5], 0.0)
        assertEquals(0.0, a.planPast, 0.0)
        assertEquals(9000.0, a.done, 0.0)
    }

    @Test fun knownPlannedDistanceIsSummedAndUnplannedRunsAddNoPlan() {
        val items = listOf(
            done(0, "Run", 3000, 9000.0, "a", plannedSec = 3000, plannedM = 10000.0, event = 1),
            done(0, "Run", 1200, 3000.0, "b"), // not planned
            planned(5, "Run", 3600, 12000.0),
        )
        val a = WeekMetrics.aggregate(WeekMetrics.Metric.DIST, items, emptyList(), mon, sun, today)
        assertTrue(a.planKnown[0])
        assertEquals(10000.0, a.planned[0], 0.0)
        assertEquals(12000.0, a.todo[5], 0.0)
        assertEquals(10000.0, a.planPast, 0.0)
        assertEquals(12000.0, a.donePast, 0.0)
    }

    @Test fun longRangesGroupByWeek() {
        val items = listOf(done(0, "Run", 3600, 10000.0, null), done(8, "Run", 1800, 5000.0, null))
        val a = WeekMetrics.aggregate(WeekMetrics.Metric.TIME, items, emptyList(), mon, mon.plusWeeks(13).minusDays(1), today)
        assertFalse(a.daily)
        assertEquals(13, a.starts.size)
        assertEquals(3600.0, a.doneAt(0), 0.0)
        assertEquals(1800.0, a.doneAt(1), 0.0)
    }

    @Test fun lastWeekTotalAndLabels() {
        val items = listOf(done(0, "Run", 3600, 10000.0, null), done(1, "WeightTraining", 1200, 0.0, null))
        assertEquals(3600.0, WeekMetrics.doneTotal(WeekMetrics.Metric.TIME, items, emptyList()), 0.0)
        assertEquals(10000.0, WeekMetrics.doneTotal(WeekMetrics.Metric.DIST, items, emptyList()), 0.0)
        assertEquals("1h58", WeekMetrics.timeText(118 * 60.0))
        assertEquals("6h40", WeekMetrics.timeText(400 * 60.0))
        assertEquals("45m", WeekMetrics.timeText(45 * 60.0))
        assertEquals("1h00", WeekMetrics.timeText(59.7 * 60))
        assertEquals("52.3", WeekMetrics.kmText(52300.0, Locale.US))
    }
}
