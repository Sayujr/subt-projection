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

    // ---- session sheet actions (SessionRules)
    private val SUBT_DAY = "Warmup\n- 15m 61-65%\n\n4x\n- 8m 95-100% (Med Int 91-94%SSp)\n- 2m 50%\n\nCooldown\n- 10m 61-65%"

    @Test fun shortenScalesTheOneMainStepToFiveMinutes() {
        val d = "- 60m 61-65%\n\nAdded by Training Today"
        val s20 = SessionRules.shorten(d, 20)!!
        assertEquals("- 50m 61-65%\n\nAdded by Training Today", s20.text)
        assertEquals(3600, s20.oldSeconds); assertEquals(3000, s20.newSeconds)
        assertEquals("- 55m 61-65%\n\nAdded by Training Today", SessionRules.shorten(d, 10)!!.text)
        assertEquals("- 40m 61-65%\n\nAdded by Training Today", SessionRules.shorten(d, 30)!!.text)
        assertEquals("60m → 50m", s20.note)
    }

    @Test fun shortenKeepsWarmupCooldownAndEveryTargetOnAnIntervalDay() {
        val s = SessionRules.shorten(SUBT_DAY, 20)!!
        assertEquals(SUBT_DAY.replace("4x", "3x"), s.text)
        assertEquals(15 * 60 + 4 * 600 + 10 * 60, s.oldSeconds); assertEquals(15 * 60 + 3 * 600 + 10 * 60, s.newSeconds)
        assertEquals(SUBT_DAY.replace("4x", "3x"), SessionRules.shorten(SUBT_DAY, 30)!!.text)
        assertEquals("4× → 3×", s.note)
        // power targets and step lengths are byte for byte what they were
        assertEquals(SUBT_DAY.lines().filter { it.startsWith("-") }, s.text.lines().filter { it.startsWith("-") })
    }

    @Test fun shortenNeverDropsBelowOneRepAndNeverDoesNothing() {
        val two = "10m easy\n\n2x\n- 5m 95-100%\n- 2m 50%"
        assertEquals("1x", SessionRules.shorten(two, 30)!!.text.lines().first { it.endsWith("x") })
        assertNull("4 reps at -10% rounds back to 4: nothing to do", SessionRules.shorten(SUBT_DAY, 10))
        assertNull("5 min step can't go lower", SessionRules.shorten("- 5m 61-65%", 30))
        assertEquals("- 5m 61-65%", SessionRules.shorten("- 10m 61-65%", 30)!!.text)
    }

    @Test fun shortenRefusesWhatItCannotReadSafely() {
        assertNull(SessionRules.shorten(null, 20)); assertNull(SessionRules.shorten("", 20))
        assertNull("no steps", SessionRules.shorten("Easy run, keep it relaxed", 20))
        assertNull("several main steps and no repeat", SessionRules.shorten("- 20m 61-65%\n- 30m 75-85%\n- 10m 61-65%", 20))
        assertNull("a distance step", SessionRules.shorten("- 5km 61-65%", 20))
        assertNull("a repeat inside a step line", SessionRules.shorten("- 3x 5m 95%", 20))
    }

    @Test fun movingTimeLosesWhatTheStepsLose() {
        val s = SessionRules.shorten("- 60m 61-65%", 20)!!
        assertEquals(2520, SessionRules.newMovingSeconds(3120, s))
        assertEquals(3000, SessionRules.newMovingSeconds(0, s))
    }

    @Test fun doubleOnlyOnAnEasyOrWorkoutDayWithOneRun() {
        val today = LocalDate.of(2026, 12, 10)
        val tomorrow = today.plusDays(1)
        assertTrue(SessionRules.canDouble(tomorrow, today, 600, listOf(Swaps.Kind.EASY)))
        assertTrue(SessionRules.canDouble(tomorrow, today, 600, listOf(Swaps.Kind.WORKOUT, Swaps.Kind.OTHER)))
        assertFalse("long-run day", SessionRules.canDouble(tomorrow, today, 600, listOf(Swaps.Kind.LONG)))
        assertFalse(SessionRules.canDouble(tomorrow, today, 600, listOf(Swaps.Kind.TT)))
        assertFalse(SessionRules.canDouble(tomorrow, today, 600, listOf(Swaps.Kind.RACE)))
        assertFalse("already two runs", SessionRules.canDouble(tomorrow, today, 600, listOf(Swaps.Kind.EASY, Swaps.Kind.EASY)))
        assertFalse("past day", SessionRules.canDouble(today.minusDays(1), today, 600, listOf(Swaps.Kind.EASY)))
        assertTrue("today before 18:00", SessionRules.canDouble(today, today, 17 * 60 + 59, listOf(Swaps.Kind.EASY)))
        assertFalse("today after 18:00", SessionRules.canDouble(today, today, 18 * 60, listOf(Swaps.Kind.EASY)))
        assertFalse(SessionRules.canDouble(tomorrow, today, 600, listOf(Swaps.Kind.OTHER)))
        assertEquals(1080, SessionRules.DOUBLE_START_MIN)
    }

    @Test fun doubleTextIsTheSameEasyStepAsOtherAddedRuns() {
        assertEquals("- 35m 61-65%\n\nnote", SessionRules.easyDoc(35, "61-65%", "note"))
    }

    @Test fun compoundOnAnEasyDayWarnsButIsAllowed() {
        val d = LocalDate.of(2026, 12, 14)
        fun days(run: Gym.RunKind) = mapOf(d to Gym.DayIn(d, run, true))
        assertEquals(emptyList<String>(), SessionRules.gymSwitchWarnings(d, true, days(Gym.RunKind.SUBT)))
        assertEquals(emptyList<String>(), SessionRules.gymSwitchWarnings(d, true, days(Gym.RunKind.TT)))
        assertEquals(emptyList<String>(), SessionRules.gymSwitchWarnings(d, true, days(Gym.RunKind.LONG)))
        assertEquals(listOf(SessionRules.BREAKS_RULE), SessionRules.gymSwitchWarnings(d, true, days(Gym.RunKind.EASY)))
        assertEquals(listOf(SessionRules.BREAKS_RULE), SessionRules.gymSwitchWarnings(d, true, days(Gym.RunKind.NONE)))
        assertEquals(listOf(SessionRules.BREAKS_RULE), SessionRules.gymSwitchWarnings(d, true, emptyMap()))
        assertEquals("isometric never breaks a rule", emptyList<String>(), SessionRules.gymSwitchWarnings(d, false, days(Gym.RunKind.EASY)))
        assertEquals("Breaks your rule: compound only on SubT / TT / Long days", SessionRules.BREAKS_RULE)
    }

    @Test fun compoundInTheWeekBeforeARaceWarnsToo() {
        val d = LocalDate.of(2026, 12, 14)
        val byDate = mapOf(d to Gym.DayIn(d, Gym.RunKind.SUBT, true), d.plusDays(5) to Gym.DayIn(d.plusDays(5), Gym.RunKind.RACE, false))
        assertEquals(listOf(SessionRules.BREAKS_RACE_RULE), SessionRules.gymSwitchWarnings(d, true, byDate))
    }

    // ---------------------------------------------------------------- gym PRs and write tally

    private fun sl(w: Double, r: Int) = Gym.SetLog("normal", w, r, null)

    private val calfHistory = listOf(
        listOf(sl(85.0, 10), sl(85.0, 10), sl(85.0, 15)),
        listOf(sl(105.0, 10), sl(105.0, 5), sl(85.0, 5)),
        listOf(sl(95.0, 8), sl(95.0, 5)),
    )

    @Test fun calfRaiseOnlyBestSetAt95Is12Reps() {
        assertEquals(listOf("PR: best set at 95 lb (12 reps)"), GymOverload.prs(listOf(sl(95.0, 10), sl(95.0, 12)), calfHistory, false))
    }

    @Test fun heavierWeightAndEstimatedOneRepMaxArePrs() {
        val p = GymOverload.prs(listOf(sl(110.0, 10), sl(110.0, 8)), calfHistory, false)
        assertTrue(p.toString(), "PR: heaviest weight" in p)
        assertTrue(p.toString(), "PR: est. 1RM" in p)
        assertTrue(p.toString(), "PR: session volume" !in p)
    }

    @Test fun sessionAndSetVolumePrs() {
        val p = GymOverload.prs(listOf(sl(85.0, 20), sl(85.0, 20), sl(85.0, 20)), calfHistory, false)
        assertTrue(p.toString(), "PR: set volume" in p)
        assertTrue(p.toString(), "PR: session volume" in p)
    }

    @Test fun noHistoryAndWarmupsGiveNoPr() {
        assertTrue(GymOverload.prs(listOf(sl(95.0, 12)), emptyList(), false).isEmpty())
        assertTrue(GymOverload.prs(listOf(Gym.SetLog("warmup", 200.0, 20, null)), calfHistory, false).isEmpty())
    }

    @Test fun writeTallyReportsWritesOnly() {
        val m = WriteTally.mark()
        assertFalse(WriteTally.wroteSince(m))
        WriteTally.note()
        assertTrue(WriteTally.wroteSince(m))
        assertFalse(WriteTally.wrote(5, 5)); assertTrue(WriteTally.wrote(5, 6))
    }
}
