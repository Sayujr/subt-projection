package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class TrendsTest {
    private val fri = LocalDate.of(2026, 3, 13) // a Friday

    @Test fun weekAndPaces() {
        val mon = fri.minusDays(4)
        val loads = (0L..4L).associate { mon.plusDays(it) to 60.0 } + (1L..28L).associate { mon.minusDays(it) to 50.0 }
        val w = Trends.week(loads, fri, plannedLeft = 120.0)
        assertEquals(listOf(60.0, 120.0, 180.0, 240.0, 300.0), w.cumulative)
        assertEquals(420.0, w.plan!!, 0.01)
        assertEquals(2, w.daysLeft)
        val last3 = w.paces.first { it.label == "Last 3 days" }
        assertEquals(420.0, last3.endsAt, 0.01)
        assertEquals(400.0, w.paces.first { it.label == "Last 4 weeks" }.endsAt, 0.01)
        assertEquals(fri.plusDays(2), Trends.crossDay(w, last3, 420.0))
        assertTrue(Trends.verdict(w)!!.second)
    }

    @Test fun todayIsCountedOnce() {
        val mon = fri.minusDays(4)
        // intervals.icu's 80 for today is 30 done and 50 still planned
        val loads = (0L..3L).associate { mon.plusDays(it) to 60.0 } + (fri to 80.0)
        fun w(day: LocalDate, load: Int, st: WorkoutStatus) = Workout("Easy", "Run", 3600, load, 0.0, st, day.toString())
        val (l, left) = Trends.split(loads, listOf(w(fri, 30, WorkoutStatus.DONE), w(fri, 50, WorkoutStatus.PLANNED), w(fri.plusDays(1), 70, WorkoutStatus.PLANNED), w(mon, 40, WorkoutStatus.PLANNED)), fri)
        val week = Trends.week(l, fri, left)
        assertEquals(270.0, week.done, 0.01); assertEquals(390.0, week.plan!!, 0.01)
    }

    @Test fun shortOfPlan() {
        val mon = fri.minusDays(4)
        val loads = (0L..4L).associate { mon.plusDays(it) to 20.0 }
        val w = Trends.week(loads, fri, plannedLeft = 300.0)
        val (t, good) = Trends.verdict(w)!!
        assertTrue(!good && t.contains("under the plan"))
    }

    @Test fun monthsAndPace() {
        val today = LocalDate.of(2026, 3, 10)
        val runs = mapOf(LocalDate.of(2026, 2, 3) to 10000.0, LocalDate.of(2026, 3, 2) to 5000.0)
        val m = Trends.months(runs, today, 2)
        assertEquals(YearMonth.of(2026, 2), m[0].ym); assertEquals(10000.0, m[0].meters, 0.1)
        assertEquals(5000.0 / 10 * 31, Trends.monthPace(m[1], today)!!, 0.1)
        assertNull(Trends.monthPace(m[1], LocalDate.of(2026, 3, 3)))
    }

    @Test fun stepsWeekNeed() {
        val mon = fri.minusDays(4)
        val steps = (0L..4L).associate { mon.plusDays(it) to 15000 }
        val (avg, left, need) = Trends.stepsWeek(steps, fri, 20000)
        assertEquals(15000, avg); assertEquals(2, left); assertEquals((140000 - 75000) / 2, need)
    }
}
