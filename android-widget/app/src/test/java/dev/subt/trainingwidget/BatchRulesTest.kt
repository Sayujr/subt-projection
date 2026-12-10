package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** Plain JUnit (no Android): the shared formatter, the type scale, quiet hours, notification channels and the Plan tab's week. */
class BatchRulesTest {
    // ---- Fmt
    @Test fun distanceIsMilesWithKmInBrackets() {
        assertEquals("9.6 mi (15.4 km)", Fmt.dist(15_430.0))
        assertEquals("0.0 mi (0.0 km)", Fmt.dist(0.0))
        assertEquals("45.3 mi (72.9 km)", Fmt.distMi(45.3))
        assertEquals("26.2 mi (42.2 km)", Fmt.dist(42_195.0))
    }

    @Test fun durationIsHoursAndMinutesFromAnHour() {
        assertEquals("1h40", Fmt.dur(100))
        assertEquals("1h00", Fmt.dur(60))
        assertEquals("2h05", Fmt.dur(125))
        assertEquals("45m", Fmt.dur(45))
        assertEquals("59m", Fmt.dur(59))
        assertEquals("0m", Fmt.dur(0))
        assertEquals("0m", Fmt.dur(-3))
    }

    @Test fun secondsRoundToTheNearestMinute() {
        assertEquals("1h40", Fmt.durSec(6000))
        assertEquals("45m", Fmt.durSec(2700))
        assertEquals("46m", Fmt.durSec(2731))
        assertEquals("45m", Fmt.durSec(2729))
        assertEquals("1h00", Fmt.durSec(3570))
    }

    @Test fun existingBuildAndWeekFormattersAgree() {
        assertEquals("1h40", MileageBuild.timeText(100))
        assertEquals("45m", MileageBuild.timeText(45))
        assertEquals("1h58", WeekMetrics.timeText(7080.0))
        assertEquals("0m", WeekMetrics.timeText(0.0))
    }

    // ---- Ui
    @Test fun typeScaleSnapsToTheNearestSize() {
        assertEquals(14f, Ui.snap(14f), 0f)
        assertEquals(10f, Ui.snap(9.5f), 0f)
        assertEquals(12f, Ui.snap(11.8f), 0f)
        assertEquals(15f, Ui.snap(14.6f), 0f)
        assertEquals(22f, Ui.snap(30f), 0f)
        assertEquals(Ui.SCALE.sorted(), Ui.SCALE)
    }

    // ---- quiet hours
    private fun t(h: Int, m: Int = 0) = LocalTime.of(h, m)

    @Test fun quietFrom23UntilSix() {
        assertTrue(QuietHours.isQuiet(t(23)))
        assertTrue(QuietHours.isQuiet(t(23, 59)))
        assertTrue(QuietHours.isQuiet(t(0)))
        assertTrue(QuietHours.isQuiet(t(0, 5)))
        assertTrue(QuietHours.isQuiet(t(5, 59)))
        assertFalse(QuietHours.isQuiet(t(6)))
        assertFalse(QuietHours.isQuiet(t(12)))
        assertFalse(QuietHours.isQuiet(t(19)))
        assertFalse(QuietHours.isQuiet(t(22, 59)))
    }

    @Test fun aQuietRefreshWaitsForSix() {
        val d = LocalDate.of(2026, 12, 10)
        assertEquals(d.atTime(12, 0), QuietHours.nextAllowed(d.atTime(12, 0)))
        assertEquals(d.plusDays(1).atTime(6, 0), QuietHours.nextAllowed(d.atTime(23, 30)))
        assertEquals(d.atTime(6, 0), QuietHours.nextAllowed(d.atTime(0, 5)))
        assertEquals(d.atTime(6, 0), QuietHours.nextAllowed(d.atTime(5, 59)))
        assertEquals(d.atTime(6, 0), QuietHours.nextAllowed(d.atTime(6, 0)))
        assertEquals(t(6), QuietHours.shift(t(3, 59)))
        assertEquals(t(9), QuietHours.shift(t(9)))
        assertEquals(t(6), QuietHours.shift(t(23, 15)))
    }

    @Test fun userRefreshesAndTheBikeRuleAreOutsideQuietHours() {
        // background refreshes sleep at night; the 19:00 bike rule only ever acts from 19:00, well before 23:00
        assertFalse(QuietHours.backgroundMayRun(LocalDateTime.of(2026, 12, 10, 2, 0)))
        assertTrue(QuietHours.backgroundMayRun(LocalDateTime.of(2026, 12, 10, 19, 0)))
        assertTrue(BikeCore.CUTOFF_HOUR < QuietHours.FROM_HOUR)
    }

    // ---- notification channels
    @Test fun everyNotificationIdHasItsGroupChannel() {
        assertEquals("n_rw", Notifier.channelFor(20))
        assertEquals("n_rw", Notifier.channelFor(25))
        assertEquals("n_gym", Notifier.channelFor(61))
        assertEquals("n_gym", Notifier.channelFor(66))
        assertEquals("n_load", Notifier.channelFor(71))
        assertEquals("n_mot", Notifier.channelFor(82))
        assertEquals("n_mot", Notifier.channelFor(88))
        assertEquals("n_other", Notifier.channelFor(1))
        assertEquals("n_other", Notifier.channelFor(40))
        assertEquals("n_other", Notifier.channelFor(IcuUndo.CHANGES_ID))
        assertEquals(NotifySettings.GROUPS.map { it.first }.sorted(), Notifier.GROUP_CHANNELS.map { it.first }.sorted())
        assertEquals(Notifier.GROUP_CHANNELS.size, Notifier.GROUP_CHANNELS.map { it.second.first }.toSet().size)
    }

    // ---- the Plan tab's week
    private fun w(name: String, type: String, date: LocalDate, sec: Int, load: Int, m: Double, st: WorkoutStatus, planned: Double? = null) =
        Workout(name, type, sec, load, m, st, date.toString(), plannedLoad = load, plannedDistanceM = planned, eventId = if (planned != null) 1L else null)

    @Test fun weekRowsMarkDoneTodayAndUpcoming() {
        val mon = LocalDate.of(2026, 12, 7)
        val today = mon.plusDays(3)   // Thursday
        val wk = listOf(
            w("Easy", "Run", mon, 3600, 42, 9000.0, WorkoutStatus.DONE, planned = 9000.0),
            w("SubT", "Run", mon.plusDays(1), 4800, 80, 12000.0, WorkoutStatus.DONE, planned = 12000.0),
            w("Missed", "Run", mon.plusDays(2), 3000, 30, 0.0, WorkoutStatus.PLANNED),
            w("SubT 2", "Run", today, 4800, 79, 0.0, WorkoutStatus.PLANNED, planned = 13000.0),
            w("Easy 2", "Run", today.plusDays(1), 3600, 29, 0.0, WorkoutStatus.PLANNED, planned = 9000.0),
        )
        val sunday = mon.plusDays(6)
        val snap = Snapshot(0L, today.toString(), emptyList(), emptyList(), week = wk,
            proj = listOf(Day(sunday.toString(), 60.0, 63.0)))
        val p = PlanData.week(snap)
        assertEquals(mon, p.monday)
        assertEquals(PlanData.Mark.DONE, p.days[0].mark)
        assertEquals(PlanData.Mark.DONE, p.days[1].mark)
        assertEquals(PlanData.Mark.MISSED, p.days[2].mark)
        assertEquals(PlanData.Mark.TODAY, p.days[3].mark)
        assertEquals(PlanData.Mark.UPCOMING, p.days[4].mark)
        assertEquals(PlanData.Mark.REST, p.days[5].mark)
        assertEquals(PlanData.Mark.REST, p.days[6].mark)
        assertTrue(PlanData.tappable(p.days[3])); assertTrue(PlanData.tappable(p.days[4]))
        assertFalse(PlanData.tappable(p.days[0])); assertFalse(PlanData.tappable(p.days[2])); assertFalse(PlanData.tappable(p.days[5]))
        assertEquals("1h00 · 42", PlanData.dayMeta(p.days[0]))
        assertEquals("", PlanData.dayMeta(p.days[5]))
        assertEquals(42 + 80, p.loadDone)
        assertEquals(42 + 80 + 30 + 79 + 29, p.loadPlan)
        assertEquals(21000.0, p.runDoneM, 0.001)
        assertEquals(9000.0 + 12000.0 + 13000.0 + 9000.0, p.runPlanM, 0.001)
        // Sunday's Form from the projection, intervals.icu's way: points mode is Fitness - Fatigue
        assertNotNull(p.sundayForm)
        assertEquals(-3.0, p.sundayForm!!, 0.001)
    }

    @Test fun sundayFormIsNullWithoutProjection() {
        val today = LocalDate.of(2026, 12, 7)
        val snap = Snapshot(0L, today.toString(), emptyList(), emptyList())
        assertNull(PlanData.sundayForm(snap, today.plusDays(6)))
    }
}
