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
    @Test fun everyNotificationIdHasItsCategoryChannel() {
        assertEquals(NotifyChannels.RW_AHEAD, Notifier.channelFor(20))
        assertEquals(NotifyChannels.RW_TODAY, Notifier.channelFor(25))
        assertEquals(NotifyChannels.GYM, Notifier.channelFor(61))
        assertEquals(NotifyChannels.WATCH, Notifier.channelFor(66))
        assertEquals(NotifyChannels.LOAD, Notifier.channelFor(71))
        assertEquals(NotifyChannels.MOTIVATION, Notifier.channelFor(82))
        assertEquals(NotifyChannels.REPORTS, Notifier.channelFor(88))
        assertEquals(NotifyChannels.RECOVERY, Notifier.channelFor(1))
        assertEquals(NotifyChannels.APP, Notifier.channelFor(40))
        assertEquals(NotifyChannels.CHANGES, Notifier.channelFor(IcuUndo.CHANGES_ID))
        assertEquals(17, Notifier.GROUP_CHANNELS.size)   // 15 + Navigation + Navigation alerts
        assertEquals(Notifier.GROUP_CHANNELS.size, Notifier.GROUP_CHANNELS.map { it.first }.toSet().size)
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
        // added easy runs are 2 equal halves (EasyRunText); without a heart-rate range only the power range is written
        assertEquals("- 17m30s 61-65%\n- 17m30s 61-65%\n\nnote", SessionRules.easyDoc(35, "61-65%", "note"))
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

    // ---- RepJudge: held power, trend against earlier reps, HR near 165
    @Test fun heldPowerIsJudgedOnTheLastTwoRepsAgainstTheFirstHalfsBest() {
        val h = RepJudge.held(listOf(313.0, 320.0, 315.0, 320.0, 319.0, 317.0))!!
        assertEquals(RepJudge.Verdict.HELD, h.verdict)
        assertEquals("Held power: last two 319/317 W vs best of first half 320 W (0%/−1%) · best rep 320 W (rep 2 and 4) · second half avg 319 W vs first half 316 W", h.text)
        // 12 reps: the first half is reps 1-6, both last reps 6% under its best
        val faded = RepJudge.held(List(6) { 330.0 } + List(6) { 310.0 })!!
        assertEquals(RepJudge.Verdict.FADED, faded.verdict)
        assertTrue(faded.text, faded.text.startsWith("Faded: rep 11 310 W, 6% under first-half best 330 W; rep 12 310 W, 6% under first-half best 330 W · best rep 330 W"))
        // only one of the last two faded: still faded, and only that rep is named
        val one = RepJudge.held(listOf(327.0, 320.0, 325.0, 326.0, 325.0, 317.0))!!
        assertEquals("Faded: rep 6 317 W, 3% under first-half best 327 W", one.text.substringBefore(" · "))
        // built needs both over +3%; one is not enough
        assertEquals(RepJudge.Verdict.BUILT, RepJudge.held(List(6) { 300.0 } + List(6) { 310.0 })!!.verdict)
        assertEquals(RepJudge.Verdict.HELD, RepJudge.held(listOf(300.0, 300.0, 300.0, 300.0, 310.0, 300.0))!!.verdict)
        // exactly 3% under is still held; two reps judge the last one only
        assertEquals(RepJudge.Verdict.HELD, RepJudge.held(listOf(300.0, 291.0))!!.verdict)
        assertTrue(RepJudge.held(listOf(300.0, 310.0), "step")!!.text.contains("last step 310 W vs best of first half 300 W (+3%) · best step 310 W (step 2)"))
        // the middle rep of an odd count is outside the first half but one of the last two when there are three
        val odd = RepJudge.held(listOf(300.0, 100.0, 320.0))!!
        assertEquals(RepJudge.Verdict.FADED, odd.verdict)
        assertTrue(odd.text, odd.text.startsWith("Faded: rep 2 100 W, 67% under first-half best 300 W"))
        assertTrue(RepJudge.held(listOf(300.0, 305.0, 320.0, 310.0))!!.text.contains("best of first half 305 W"))
        assertTrue(RepJudge.held(listOf(320.0, 320.0, 320.0, 310.0))!!.text.contains("(reps 1, 2 and 3)"))
        assertTrue(RepJudge.held(listOf(320.0, 320.0, 320.0, 320.0))!!.text.contains("last two 320/320 W vs best of first half 320 W (0%/0%)"))
        assertNull(RepJudge.held(listOf(320.0)))
        assertNull(RepJudge.held(listOf(320.0, null)))
    }

    private fun hist(date: String, w: Double?, sec: Int = 360, id: String = "h$date$w") = SubtRep(id, date, "6'x6 repeats", 1, sec, 4.3, 160.0, 166.0, w)

    @Test fun trendAgainstSameLengthEarlierReps() {
        val three = listOf(328.0, 300.0, 310.0, 312.0, 314.0, 316.0, 318.0, 314.0).mapIndexed { i, w -> hist("2026-11-${10 + i}", w) }
        // 600 s and 330 s reps (outside 345–375 s), pre-switch reps and today's own reps are left out
        val history = three + hist("2026-06-01", 331.0) + hist("2026-11-20", 400.0, sec = 600) + hist("2026-04-01", 500.0) + hist("2026-12-10", 450.0, id = "today") + hist("2026-11-15", 420.0, sec = 330, id = "x")
        val today = listOf(313.0, 320.0, 315.0, 320.0, 319.0, 317.0)
        val base = "vs last 3 months (6' reps): best rep today 320 W vs best 3-month rep 328 W (Tue 10 Nov, rep 1; −8) · today's avg 317 W vs 3-month avg 314 W (+3)"
        assertEquals("$base · best in 12 months 331 W (Mon 1 Jun, rep 1)", RepJudge.trend(today, List(6) { 360 }, "2026-12-10", "today", history))
        // the latest season start on or before the workout date gives "this season"; a start after it is ignored
        assertEquals("$base · best this season (2026) and in 12 months 331 W (Mon 1 Jun, rep 1)", RepJudge.trend(today, List(6) { 360 }, "2026-12-10", "today", history, "2025-11-30", "2026"))
        assertEquals("$base · best this season 328 W (Tue 10 Nov, rep 1) · best in 12 months 331 W (Mon 1 Jun, rep 1)", RepJudge.trend(today, List(6) { 360 }, "2026-12-10", "today", history, "2026-07-01", ""))
        // the planned 6' counts even when the reps ran a few seconds off
        assertEquals("$base · best in 12 months 331 W (Mon 1 Jun, rep 1)", RepJudge.trend(today, List(6) { 360 }, "2026-12-10", "today", history.map { if (it.seconds == 360) it.copy(seconds = 357) else it }))
        assertEquals("$base · best in 12 months 331 W (Mon 1 Jun, rep 1)", RepJudge.trend(today, List(6) { 360 }, "2026-12-10", "today", history.map { if (it.seconds == 360) it.copy(seconds = 375) else it }))
        assertNull("390 s is too far", RepJudge.trend(today, List(6) { 360 }, "2026-12-10", "today", history.map { if (it.seconds == 360) it.copy(seconds = 390) else it }))
        assertNull("330 s is too far", RepJudge.trend(today, List(6) { 360 }, "2026-12-10", "today", history.map { if (it.seconds == 360) it.copy(seconds = 330) else it }))
        // 5' reps match only 5' reps
        assertNull(RepJudge.trend(today, List(6) { 300 }, "2026-12-10", "today", history))
    }

    @Test fun trendNeedsThreeSameLengthRepsAndNamesNewBests() {
        val two = listOf(hist("2026-11-01", 320.0), hist("2026-11-02", 322.0), hist("2026-11-03", 321.0, sec = 480))
        assertNull(RepJudge.trend(listOf(320.0), listOf(360), "2026-12-10", "t", two))
        val enough = two + hist("2026-11-04", 318.0)
        val line = RepJudge.trend(listOf(330.0, 325.0), listOf(360, 362), "2026-12-10", "t", enough, "2025-11-30", "2026")!!
        assertTrue(line, line.contains("a new best this season (2026) and in 12 months (was 322 W, Mon 2 Nov, rep 1)"))
        assertNull(RepJudge.trend(listOf(null), listOf(360), "2026-12-10", "t", enough))
        assertNull(RepJudge.trend(listOf(320.0), listOf(360), "2026-12-10", "t", emptyList()))
    }

    @Test fun trendShowsTheSeasonBestEvenWhenNoSimilarRepIsInTheSeasonYet() {
        // season started after the last similar rep: today's own reps are the season's reps (this was hidden before)
        val h = listOf(hist("2026-11-10", 328.0), hist("2026-11-11", 300.0), hist("2026-11-12", 310.0), hist("2026-06-01", 331.0))
        val today = listOf(313.0, 320.0, 315.0)
        val line = RepJudge.trendLinked(today, List(3) { 360 }, "2026-12-10", "today", h, "2026-12-01", "2027")!!
        assertTrue(line.text, line.text.contains(" · best this season (2027) 320 W (today, rep 2) · best in 12 months 331 W (Mon 1 Jun, rep 1)"))
        // a season with an earlier rep that today beats: "a new best", and still a separate 12-month clause
        val l2 = RepJudge.trendLinked(today, List(3) { 360 }, "2026-12-10", "today", h, "2026-11-11", "2027")!!
        assertTrue(l2.text, l2.text.endsWith(" · a new best this season (2027) (was 310 W, Thu 12 Nov, rep 1) · best in 12 months 331 W (Mon 1 Jun, rep 1)"))
        // no season at all: only the 12-month clause
        assertTrue(RepJudge.trend(today, List(3) { 360 }, "2026-12-10", "today", h)!!.endsWith(" · best in 12 months 331 W (Mon 1 Jun, rep 1)"))
    }

    @Test fun trendLinksPointAtTheDatedBestsWorkouts() {
        val h = listOf(hist("2026-11-10", 328.0, id = "a1"), hist("2026-11-11", 300.0, id = "a2"), hist("2026-11-12", 310.0, id = "a3"), hist("2026-06-01", 331.0, id = "old"))
        val l = RepJudge.trendLinked(listOf(313.0, 320.0, 315.0), List(3) { 360 }, "2026-12-10", "today", h, "2025-11-30", "2026")!!
        assertEquals(listOf("a1", "old"), l.links.map { it.activityId })
        assertEquals(listOf("Tue 10 Nov, rep 1", "Mon 1 Jun, rep 1"), l.links.map { l.text.substring(it.start, it.end) })
        // the note text is plain: same words, no link data needed
        assertEquals(l.text, RepJudge.trend(listOf(313.0, 320.0, 315.0), List(3) { 360 }, "2026-12-10", "today", h, "2025-11-30", "2026"))
    }

    @Test fun bestOfPicksPowerThenLatestDayAndNumbersTheRep() {
        val a = listOf(SubtRep("x", "2026-11-01", "n", 3, 360, 4.3, 160.0, 166.0, 320.0), SubtRep("x", "2026-11-01", "n", 5, 360, 4.3, 160.0, 166.0, 326.0), SubtRep("x", "2026-11-01", "n", 7, 360, 4.3, 160.0, 166.0, 310.0))
        val b = RepJudge.bestOf(a, "2026-01-01")!!
        assertEquals(RepJudge.Best(326.0, "2026-11-01", "x", 2), b)
        assertEquals("Sun 1 Nov, rep 2", RepJudge.bestLabel(b))
        // equal to the whole watt: the more recent day wins
        val tie = a + SubtRep("y", "2026-11-20", "n", 1, 360, 4.3, 160.0, 166.0, 326.4)
        assertEquals("y", RepJudge.bestOf(tie, "2026-01-01")!!.activityId)
        assertNull(RepJudge.bestOf(a, "2026-12-01"))
        assertEquals("Sun 1 Nov", RepJudge.bestLabel(RepJudge.Best(1.0, "2026-11-01", "x", null)))
    }

    @Test fun linkedTextJoinsAndRelinksRecapLines() {
        val own = listOf(Linked("plain"), LinkedBuilder().add("best ").link("Tue 10 Nov", "a1").add(" ok").build())
        val j = Linked.join(own)
        assertEquals("plain\nbest Tue 10 Nov ok", j.text)
        assertEquals(listOf(Link(11, 21, "a1")), j.links)
        // a recap read back from the note keeps links only for lines the app still words identically
        val back = Linked.relink(listOf("plain", "best Tue 10 Nov ok", "best Wed 11 Nov ok"), own)
        assertEquals(emptyList<Link>(), back[0].links); assertEquals(1, back[1].links.size); assertEquals(emptyList<Link>(), back[2].links)
        assertEquals(Link(11, 21, "a1"), Linked.join(back).links.single())
        assertEquals("", LinkedBuilder().link("", "a1").build().links.joinToString())
    }

    @Test fun hrNear165Line() {
        assertEquals("HR vs 165: 62% under 165 · 30% 165–168 · 8% 168–172 · peak 169", RepJudge.hrNear165(listOf(620.0, 300.0, 80.0, 0.0), 169.4))
        assertEquals("HR vs 165: 50% under 165 · 25% 165–168 · 20% 168–172 · 5% over 172 · peak 175", RepJudge.hrNear165(listOf(500.0, 250.0, 200.0, 50.0), 175.0))
        assertNull(RepJudge.hrNear165(null, 160.0))
        assertNull(RepJudge.hrNear165(listOf(0.0, 0.0, 0.0, 0.0), 160.0))
    }

    // ---- Form line: a segment crossing a zone limit is drawn in each zone's colour
    @Test fun formLineIsCutAtZoneLimits() {
        val p = FormZone.pieces(12.0, 4.0)
        assertEquals(listOf(FormZone.FRESH, FormZone.GREY), p.map { it.zone })
        assertEquals(5.0, p[0].v1, 1e-9); assertEquals(7.0 / 8.0, p[0].t1, 1e-9)
        assertEquals(listOf(FormZone.GREY), FormZone.pieces(-4.0, 3.0).map { it.zone })
        assertEquals(listOf(FormZone.FRESH, FormZone.GREY, FormZone.OPTIMAL), FormZone.pieces(8.0, -12.0).map { it.zone })
        assertEquals(listOf(FormZone.GREY), FormZone.pieces(0.0, 0.0).map { it.zone })
    }

    @Test fun missedWaitsTill21WhenNoWindowLeft() {
        val w = listOf(25_200L to 36_000L, 63_000L to 72_000L)   // 07–10, 17:30–20:00 (seconds of the day)
        assertFalse(RwText.missedDue(w[1], w, 72_300L, 20 * 60 + 5))       // 20:05, last window just closed
        assertTrue(RwText.missedDue(w[1], w, 75_700L, 21 * 60 + 2))        // 21:02
        assertTrue(RwText.missedDue(w[0], w, 39_600L, 11 * 60))            // 11:00, later window still to come
        assertFalse(RwText.missedDue(w[0], w, 50_400L, 14 * 60))           // >3 h after the close
    }

    @Test fun runThenGymStack() {
        // Pottruck 06:00–20:00, gym mid-run: 63 min run reaches the gym at 51 min, 15 min gym: start by 20:00 − 15 − 51 = 18:54
        assertEquals(18 * 60 + 54, GymHours.stackStartBy(20 * 60, 20, 63))
        assertEquals(GymHours.Stack.NONE, GymHours.stackState(17 * 60, 360, 1200, 20, 63))
        assertEquals(GymHours.Stack.HEADS_UP, GymHours.stackState(18 * 60 + 20, 360, 1200, 20, 63))
        assertEquals(GymHours.Stack.MISSED, GymHours.stackState(19 * 60, 360, 1200, 20, 63))
        assertEquals("Start your 1h03 run by 18:54: run to Pottruck, 15 min gym before it closes at 20:00, last 12 min after",
            GymHours.stackText(GymHours.POTROCK, 1200, 20, 63))
        assertEquals(GymHours.Stack.NONE, GymHours.stackState(20 * 60 + 5, 360, 1200, 20, 63))
    }

    @Test fun lateNudgeFrom19Till21() {
        val w = listOf(25_200L to 36_000L)
        assertFalse(RwText.lateNudgeDue(w, 64_800L, 18 * 60))
        assertTrue(RwText.lateNudgeDue(w, 70_000L, 19 * 60 + 30))
        assertFalse(RwText.lateNudgeDue(w, 76_000L, 21 * 60 + 5))
        assertFalse(RwText.lateNudgeDue(listOf(68_000L to 72_000L), 70_000L, 19 * 60 + 30))
        assertTrue(RwText.lateNudge("SubT", 63, null).body.contains("start by 19:57"))
        assertTrue(RwText.lateNudge("120m E-Steady", 140, null, 19 * 60 + 30).body.contains("even a shorter run still counts today"))
    }

    @Test fun blankGymStubIsFlagged() {
        val zone = java.time.ZoneOffset.UTC
        val plan = Workout("Gym · Isometric", "WeightTraining", 1200, 5, 0.0, WorkoutStatus.PLANNED, date = "2026-12-12", eventId = 1L)
        val stub = Workout("Intervals.icu Activity", "", 0, 0, 0.0, WorkoutStatus.DONE, date = "2026-12-12", activityId = "21325841657", startLocal = "2026-12-12T19:24:18")
        val other = stub.copy(date = "2026-12-11", activityId = "21325841600")      // no gym planned that day: left alone
        val hevyOld = HevyWorkout("h0", "Isometrics", java.time.Instant.parse("2026-12-08T01:46:47Z"), java.time.Instant.parse("2026-12-08T02:11:27Z"), emptyList())
        val shown = GymLink.fillStravaFromHevy(listOf(plan, stub, other), listOf(hevyOld), zone)
        assertEquals(GymLink.BLANK_NAME, shown[1].name)
        assertEquals("Intervals.icu Activity", shown[2].name)
        // with that day's Hevy workout it is the real session, not blank
        val hevyToday = HevyWorkout("h1", "Fb", java.time.Instant.parse("2026-12-12T19:24:18Z"), java.time.Instant.parse("2026-12-12T19:37:46Z"), emptyList())
        assertFalse(GymLink.fillStravaFromHevy(listOf(plan, stub), listOf(hevyOld, hevyToday), zone)[1].name == GymLink.BLANK_NAME)
    }

    @Test fun whatIfFormMatchesTodayRounding() {
        val d = LocalDate.of(2026, 12, 12)
        val sr = WhatIf.Series(listOf(d), listOf(56.699078), listOf(54.277485))
        val was = FormCalc.percent
        try {
            FormCalc.percent = true
            assertEquals(5, Math.round(sr.formShownOn(d)!!).toInt())     // (57 − 54) / 57, as intervals.icu shows it
            assertEquals(4, Math.round(sr.formOn(d)!!).toInt())          // from the decimals
        } finally { FormCalc.percent = was }
    }

    // ---- add a session from the Today tab
    @Test fun addGymOffersIsometricAndCompound() {
        assertEquals(listOf(Gym.Kind.ISO, Gym.Kind.COMPOUND), SessionRules.addGymKinds())
        assertEquals(listOf(30, 45, 60), SessionRules.ADD_RUN_MINUTES)
        assertEquals("1h00", Fmt.dur(60))
    }

    @Test fun addActionsOnlyOnEmptyDays() {
        assertTrue(SessionRules.offerAddGym(null, false))
        assertTrue(SessionRules.offerAddGym(Gym.Kind.NONE, false))
        assertFalse(SessionRules.offerAddGym(Gym.Kind.ISO, false))
        assertFalse(SessionRules.offerAddGym(Gym.Kind.NONE, true))
        assertTrue(SessionRules.offerAddWorkout(0))
        assertFalse(SessionRules.offerAddWorkout(1))
    }

    @Test fun addCompoundDefaultsToThePlansNextLift() {
        assertEquals(Gym.Lift.SQUAT, SessionRules.defaultAddLift(Gym.Lift.SQUAT, Gym.Lift.BENCH))
        assertEquals(Gym.Lift.BENCH, SessionRules.defaultAddLift(null, Gym.Lift.BENCH))
        assertNull(SessionRules.defaultAddLift(null, null))
    }

    @Test fun addCompoundWarnsOffRunTypeDays() {
        val d = LocalDate.of(2026, 12, 14)
        val easy = mapOf(d to Gym.DayIn(d, Gym.RunKind.EASY, true))
        assertTrue(SessionRules.addGymWarnings(d, easy).contains(SessionRules.BREAKS_RULE))
        val subt = mapOf(d to Gym.DayIn(d, Gym.RunKind.SUBT, true))
        assertFalse(SessionRules.addGymWarnings(d, subt).contains(SessionRules.BREAKS_RULE))
    }

    @Test fun addRunStartAndPreviewText() {
        assertEquals(10 * 60, SessionRules.addRunStartMin(9 * 60 + 40))
        assertEquals(10 * 60 + 30, SessionRules.addRunStartMin(10 * 60 + 15))
        assertEquals(22 * 60, SessionRules.addRunStartMin(23 * 60))
        assertEquals("Back squat 3×5 @ 145 lb · technique", SessionRules.compoundPreview("Back squat", "3×5 @ 145 lb", true, false))
        assertEquals("Deadlift 3×5 @ 200 lb", SessionRules.compoundPreview("Deadlift", "3×5 @ 200 lb", false, false))
    }

    @Test fun gymSqueezeOnlyWhenItMatters() {
        // gym closes 20:00, 63 min run: start by 18:54
        assertNull("window ends early enough: no warning", GymHours.squeezeText(1200, 20, 63, 15 * 60, 19 * 60, 12 * 60))
        assertEquals("Gym at risk: to fit it mid-run, start by 18:54 (closes 20:00)", GymHours.squeezeText(1200, 20, 63, 15 * 60, 22 * 60, 12 * 60))
        assertNull("latest start passed: the late nudge covers it", GymHours.squeezeText(1200, 20, 63, 15 * 60, 22 * 60, 19 * 60))
        assertEquals("Gym at risk: it won't fit mid-run in this window (closes 20:00). The run still fits", GymHours.squeezeText(1200, 20, 63, 19 * 60, 22 * 60, 12 * 60))
    }

    @Test fun holdHrCapFollowsTheDayType() {
        assertEquals(168, Verdict.capHr(Verdict.Plan.QUALITY, 153))
        assertEquals(145, Verdict.capHr(Verdict.Plan.LONG, 153))
        assertEquals(124, Verdict.capHr(Verdict.Plan.EASY, 153))
        assertNull(Verdict.capHr(Verdict.Plan.REST, 153))
    }
}
