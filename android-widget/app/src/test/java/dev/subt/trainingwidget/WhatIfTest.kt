package dev.subt.trainingwidget

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.exp

/** The "what if I miss it" projections: planned loads recovered from the snapshot, scenarios, gaps, doubles, the notification rules. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WhatIfTest {
    private lateinit var ctx: Context
    private val kc = 1 - exp(-1.0 / 42)
    private val today = LocalDate.of(2026, 12, 7)   // a Monday; the tests only use the dates they build

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        Net.offline = true
    }

    private fun run(name: String, load: Int, date: LocalDate, secs: Int = 3600, start: String = "07:00:00") =
        Workout(name, "Run", secs, load, 10000.0, WorkoutStatus.PLANNED, date.toString(), startLocal = "${date}T$start")

    /**
     * Steady 50-a-day history, then [plan] loads projected like intervals.icu does. Today's wellness row is intervals.icu's: it already
     * counts today's planned session(s), so it holds the end-of-today values after today's planned load, and the projection starts from it.
     */
    private fun snap(plan: Map<LocalDate, Double>, items: List<Workout>, doubles: List<PlannedDouble> = emptyList(), races: List<Race> = emptyList(), end: Int = 80): Snapshot {
        val k7 = 1 - exp(-1.0 / 7)
        var c = 50.0; var a = 50.0
        val before = (60 downTo 1).map { Day(today.minusDays(it.toLong()).toString(), 50.0, 50.0) }
        val todayLoad = plan[today] ?: 0.0
        c += (todayLoad - c) * kc; a += (todayLoad - a) * k7
        val days = before + Day(today.toString(), c, a)
        val proj = (1..end).map { i ->
            val l = plan[today.plusDays(i.toLong())] ?: 0.0
            c += (l - c) * kc; a += (l - a) * k7
            Day(today.plusDays(i.toLong()).toString(), c, a)
        }
        return Snapshot(0, today.toString(), days, emptyList(), items.filter { it.date <= today.plusDays(6).toString() }, 0, races, proj,
            ahead = items.filter { it.date > today.plusDays(6).toString() }, doubles = doubles)
    }

    private fun plan(vararg p: Pair<Int, Double>): Map<LocalDate, Double> = (0..80).associate { today.plusDays(it.toLong()) to (p.toMap()[it] ?: 50.0) }

    @Test fun plannedLoadsAreRecoveredFromTheProjection() {
        val pl = plan(0 to 40.0, 1 to 60.0, 2 to 0.0, 3 to 85.0)
        // today's 40 is a planned session on the week list: it is what is still to do today
        val s = snap(pl, listOf(run("Easy", 40, today)))
        val b = WhatIf.baseLoads(s, today)
        assertEquals(40.0, b[today]!!, 0.01)
        assertEquals(60.0, b[today.plusDays(1)]!!, 0.2)
        assertEquals(0.0, b[today.plusDays(2)]!!, 0.2)
        assertEquals(85.0, b[today.plusDays(3)]!!, 0.2)
        assertEquals(50.0, b[today.plusDays(30)]!!, 0.2)
    }

    @Test fun planLineIsIntervalsIcusOwnEvenWithItsSeparateFatigueLoad() {
        // intervals.icu feeds Fatigue a little less load than Fitness (e.g. gym 2.5 lower): its line is followed exactly
        val k7 = 1 - exp(-1.0 / 7)
        val base = snap(plan(0 to 40.0), emptyList())
        var c = base.proj.first().ctl; var a = base.proj.first().atl
        val proj = base.proj.mapIndexed { i, d ->
            if (i == 0) d else { c += (60.0 - c) * kc; a += (56.0 - a) * k7; Day(d.date, c, a) }
        }
        val s = base.copy(proj = proj)
        val sr = WhatIf.simulate(s, today, WhatIf.baseLoads(s, today), today.plusDays(40))!!
        val p = proj.first { it.date == today.plusDays(40).toString() }
        assertEquals(p.ctl, sr.ctlOn(today.plusDays(40))!!, 0.1)
        assertEquals(p.atl, sr.atlOn(today.plusDays(40))!!, 0.1)
    }

    @Test fun simulationMatchesTheSnapshotProjection() {
        val s = snap(plan(0 to 40.0, 1 to 90.0), emptyList())
        val sr = WhatIf.simulate(s, today, WhatIf.baseLoads(s, today), today.plusDays(40))!!
        val p = s.proj.first { it.date == today.plusDays(40).toString() }
        assertEquals(p.ctl, sr.ctlOn(today.plusDays(40))!!, 0.05)
        assertEquals(p.atl, sr.atlOn(today.plusDays(40))!!, 0.05)
    }

    @Test fun skippingTheNextRunLowersFitnessByItsShare() {
        val run = run("60m E-Steady", 50, today.plusDays(1))
        val s = snap(plan(0 to 0.0), listOf(run))
        val inp = WhatIf.Input(s, today)
        val sc = WhatIf.scenario(WhatIf.Kind.SKIP_TODAY, inp)!!
        assertEquals(today.plusDays(2), sc.afterDay)
        assertEquals(-50.0, sc.loadDelta, 0.01)
        val base = WhatIf.simulate(s, today, WhatIf.baseLoads(s, today), today.plusDays(60))!!
        val alt = WhatIf.simulate(s, today, sc.loads, today.plusDays(60))!!
        // day of the run: Fitness is lower by load × (1/42)
        assertEquals(50 * kc, base.ctlOn(today.plusDays(1))!! - alt.ctlOn(today.plusDays(1))!!, 0.1)
        assertTrue(alt.atlOn(today.plusDays(2))!! < base.atlOn(today.plusDays(2))!!)
        // the Fitness gap halves in about a month (τ 42 → half-life ≈ 29 days)
        val half = WhatIf.halfGone(base, alt, sc.afterDay)!!
        assertTrue(java.time.temporal.ChronoUnit.DAYS.between(sc.afterDay, half) in 20..40)
    }

    @Test fun lateEveningSkipsTodayAndTakesTheNextDaysRun() {
        val s = snap(plan(), listOf(run("Easy", 30, today), run("SubT", 70, today.plusDays(1))))
        val sc = WhatIf.scenario(WhatIf.Kind.SKIP_TODAY, WhatIf.Input(s, today, evening = true))!!
        assertEquals("SubT", sc.skipped.single().name)
    }

    @Test fun missingDaysDropsEverySessionInThem() {
        val items = listOf(run("Easy", 30, today.plusDays(1)), run("SubT", 70, today.plusDays(2)), run("Long", 120, today.plusDays(3), 7800), run("Easy", 40, today.plusDays(4)))
        val s = snap(plan(1 to 30.0, 2 to 70.0, 3 to 120.0, 4 to 40.0), items)
        val sc = WhatIf.scenario(WhatIf.Kind.MISS_DAYS, WhatIf.Input(s, today, missDays = 3))!!
        assertEquals(3, sc.skipped.size)
        assertEquals(today.plusDays(4), sc.loads.keys.first { it == today.plusDays(4) })
        assertEquals(0.0, sc.loads[today.plusDays(2)]!!, 0.01)
        assertEquals(40.0, sc.loads[today.plusDays(4)]!!, 0.5)
        // days +1..+3 are missed, so the first day after them is +4
        assertEquals(today.plusDays(4), sc.afterDay)
    }

    @Test fun doublesAreTheLaterRunOfTwoOnADay() {
        val d = today.plusDays(3)
        val items = listOf(run("AM SubT", 80, d, start = "07:00:00"), run("PM easy", 25, d, secs = 2400, start = "17:00:00"))
        val s = snap(plan(3 to 105.0), items)
        val dbl = WhatIf.doubles(s, today, false).single()
        assertEquals(d, dbl.date); assertEquals("PM easy", dbl.name); assertEquals(25.0, dbl.load, 0.01)
        val sc = WhatIf.scenario(WhatIf.Kind.SKIP_DOUBLE, WhatIf.Input(s, today))!!
        assertEquals(80.0, sc.loads[d]!!, 0.5)
        val asPlanned = WhatIf.scenario(WhatIf.Kind.AS_PLANNED, WhatIf.Input(s, today))!!
        val base = WhatIf.simulate(s, today, WhatIf.baseLoads(s, today), today.plusDays(40))!!
        val alt = WhatIf.simulate(s, today, asPlanned.loads, today.plusDays(40))!!
        assertTrue("doubles add Fitness", base.ctlOn(today.plusDays(40))!! > alt.ctlOn(today.plusDays(40))!!)
    }

    @Test fun noDoublesNoPages() {
        val s = snap(plan(), listOf(run("Easy", 30, today.plusDays(1))))
        assertNull(WhatIf.scenario(WhatIf.Kind.AS_PLANNED, WhatIf.Input(s, today)))
        assertNull(WhatIf.scenario(WhatIf.Kind.SKIP_DOUBLE, WhatIf.Input(s, today)))
    }

    @Test fun doublesBeyondThisWeekComeFromTheSnapshotList() {
        val far = today.plusDays(20)
        val s = snap(plan(), emptyList(), doubles = listOf(PlannedDouble(far.toString(), 30.0)))
        val dbl = WhatIf.doubles(s, today, false).single()
        assertEquals(far, dbl.date)
        assertNull("not within 7 days → no skip-the-double page", WhatIf.scenario(WhatIf.Kind.SKIP_DOUBLE, WhatIf.Input(s, today)))
        assertNotNull(WhatIf.scenario(WhatIf.Kind.AS_PLANNED, WhatIf.Input(s, today)))
    }

    @Test fun addingEasyMinutesRaisesFitness() {
        val s = snap(plan(), emptyList())
        val sc = WhatIf.scenario(WhatIf.Kind.ADD_EASY, WhatIf.Input(s, today))!!
        assertEquals(22.5, sc.loadDelta, 0.01)
        val base = WhatIf.simulate(s, today, WhatIf.baseLoads(s, today), today.plusDays(30))!!
        val alt = WhatIf.simulate(s, today, sc.loads, today.plusDays(30))!!
        assertTrue(alt.ctlOn(today.plusDays(30))!! > base.ctlOn(today.plusDays(30))!!)
    }

    @Test fun movingARunToARestDayCostsAlmostNothing() {
        val s = snap(plan(1 to 60.0, 2 to 0.0), listOf(run("60m E-Steady", 60, today.plusDays(1))))
        val inp = WhatIf.Input(s, today)
        val sc = WhatIf.scenario(WhatIf.Kind.SKIP_TODAY, inp)!!
        val mv = WhatIf.bestMove(s, today, WhatIf.baseLoads(s, today), sc, today.plusDays(30), today.plusDays(60))!!
        assertEquals(today.plusDays(2), mv.date)
        assertTrue(mv.cost < WhatIf.SAME)
    }

    @Test fun noFreeRestDayMeansNoMove() {
        val s = snap(plan(1 to 60.0), listOf(run("60m E-Steady", 60, today.plusDays(1))))
        val sc = WhatIf.scenario(WhatIf.Kind.SKIP_TODAY, WhatIf.Input(s, today))!!
        assertNull(WhatIf.bestMove(s, today, WhatIf.baseLoads(s, today), sc, today.plusDays(30), today.plusDays(60), reach = 3))
    }

    @Test fun theSamePlanPassesItsOwnWeeks() {
        val s = snap(plan(), emptyList())
        val b = WhatIf.baseLoads(s, today)
        val sr = WhatIf.simulate(s, today, b, today.plusDays(80))!!
        val (pass, n) = WhatIf.weeksPassing(sr, b, b, today, WeekOutlook.Rules(0.0, 0.95, 15))
        assertTrue(n >= 8)
        assertEquals(n, pass)
    }

    @Test fun checkpointsFindTheTtAndTheTaper() {
        val race = Race(today.plusDays(100).toString(), "Spring Marathon", "Run", "RACE_A")
        val tt = run("5K TT", 55, today.plusDays(12))
        val s = snap(plan(), listOf(tt), races = listOf(race))
        val cp = WhatIf.checkpoints(s, today)
        assertEquals(today.plusDays(12), cp.tt)
        assertEquals(today.plusDays(86), cp.taper)
        assertEquals(today.plusDays(100), cp.race)
    }

    @Test fun snapshotKeepsDoubles() {
        val s = snap(plan(), emptyList(), doubles = listOf(PlannedDouble("2026-12-20", 31.5))).copy(doubleHistory = 3 to 8)
        val back = Snapshot.fromJson(s.toJson())!!
        assertEquals(listOf(PlannedDouble("2026-12-20", 31.5)), back.doubles)
        assertEquals(3 to 8, back.doubleHistory)
    }

    @Test fun doublesLineSaysWhatYouDid() {
        assertEquals("Doubles add +5.3 Fitness by the taper · you did 3 of your last 8 planned doubles", WhatIf.doublesLine(5.3, "the taper", 3 to 8))
        assertEquals("Doubles add +1.0 Fitness by the taper", WhatIf.doublesLine(1.0, "the taper", null))
    }

    // ---- item 7: notifications agree with the Week card
    @Test fun weekAtRiskNotificationOnlyForAtRisk() {
        fun res(st: WeekOutlook.State) = WeekOutlook.Result(st, "why", null, 0.0)
        assertTrue(WeekOutlook.shouldNotify(res(WeekOutlook.State.AT_RISK)))
        assertTrue(!WeekOutlook.shouldNotify(res(WeekOutlook.State.ON_TRACK)))
        assertTrue(!WeekOutlook.shouldNotify(res(WeekOutlook.State.RECOVERY)))
        assertTrue(!WeekOutlook.shouldNotify(null))
    }

    @Test fun streakSafeFollowsTheCard() {
        fun res(st: WeekOutlook.State) = WeekOutlook.Result(st, null, null, 0.0)
        assertTrue(WeekOutlook.streakSafe(res(WeekOutlook.State.ON_TRACK)))
        assertTrue(WeekOutlook.streakSafe(res(WeekOutlook.State.RECOVERY)))
        assertTrue(!WeekOutlook.streakSafe(res(WeekOutlook.State.AT_RISK)))
        assertTrue(!WeekOutlook.streakSafe(res(WeekOutlook.State.LOST)))
        assertTrue(!WeekOutlook.streakSafe(null))
    }

    // ---- 1.225 feedback: short subtitle, plain consequence, Min line, chips

    private fun gym(name: String, load: Int, date: LocalDate) =
        Workout(name, "WeightTraining", 2400, load, 0.0, WorkoutStatus.PLANNED, date.toString(), startLocal = "${date}T18:00:00")

    @Test fun subtitleCountsSessionsByKind() {
        val sk = listOf(WhatIf.Skipped(today, "a", 60.0), WhatIf.Skipped(today, "b", 60.0), WhatIf.Skipped(today, "c", 60.0),
            WhatIf.Skipped(today, "g1", 30.0, WhatIf.Sport.GYM), WhatIf.Skipped(today, "g2", 27.0, WhatIf.Sport.GYM))
        assertEquals("3 runs + 2 gym · \u2212237 load", WhatIf.countsLine(sk, emptyMap()))
        assertEquals("1 run · \u221250 load", WhatIf.countsLine(listOf(WhatIf.Skipped(today, "x", 50.0)), emptyMap()))
        val items = listOf(run("Easy", 30, today.plusDays(1)), gym("Gym · Isometric", 20, today.plusDays(1)))
        val s = snap(plan(1 to 50.0), items)
        val sc = WhatIf.scenario(WhatIf.Kind.MISS_DAYS, WhatIf.Input(s, today, missDays = 2))!!
        assertEquals("1 run + 1 gym · \u221250 load", sc.subtitle)
    }

    @Test fun consequenceIsOnePlainLine() {
        val s = snap(plan(0 to 0.0), listOf(run("60m E-Steady", 50, today.plusDays(1))))
        val sc = WhatIf.scenario(WhatIf.Kind.SKIP_TODAY, WhatIf.Input(s, today))!!
        val base = WhatIf.simulate(s, today, WhatIf.baseLoads(s, today), today.plusDays(80))!!
        val alt = WhatIf.simulate(s, today, sc.loads, today.plusDays(80))!!
        val t = WhatIf.consequence(sc, base, alt, today, WeekOutlook.State.AT_RISK)
        assertTrue(t, t.startsWith("Wed 9 Dec: Fitness ") && t.contains(" instead of ") && t.endsWith("Streak at risk."))
        assertTrue(t, !t.contains("back on plan"))
        assertTrue(!WhatIf.consequence(sc, base, alt, today, WeekOutlook.State.ON_TRACK).contains("streak"))
        val tiny = snap(plan(0 to 0.0, 1 to 1.0), listOf(run("Easy", 1, today.plusDays(1))))
        val sc2 = WhatIf.scenario(WhatIf.Kind.SKIP_TODAY, WhatIf.Input(tiny, today))!!
        val b2 = WhatIf.simulate(tiny, today, WhatIf.baseLoads(tiny, today), today.plusDays(30))!!
        val a2 = WhatIf.simulate(tiny, today, sc2.loads, today.plusDays(30))!!
        assertEquals("No change you'd see: Fitness stays within 0.1 of plan.", WhatIf.consequence(sc2, b2, a2, today, null))
    }

    @Test fun datesAreWrittenOutInFull() {
        assertEquals("Mon 7 Dec", WhatIf.dateLabel(today))
        assertEquals("Tue 8 Dec", WhatIf.dateLabel(today.plusDays(1)))
        assertEquals("Sat 2 Jan", WhatIf.dateLabel(LocalDate.of(2027, 1, 2)))
    }

    @Test fun halfGoneIsTheFirstDayTheGapHasHalved() {
        val dates = (0..4).map { today.plusDays(it.toLong()) }
        val base = WhatIf.Series(dates, listOf(50.0, 50.0, 50.0, 50.0, 50.0), List(5) { 0.0 })
        val alt = WhatIf.Series(dates, listOf(50.0, 49.0, 49.4, 49.6, 49.9), List(5) { 0.0 })
        // gap on day 1 is 1.0; first day at or under 0.5 is day 3
        assertEquals(dates[3], WhatIf.halfGone(base, alt, dates[1]))
        val slow = WhatIf.Series(dates, listOf(50.0, 49.0, 49.1, 49.2, 49.3), List(5) { 0.0 })
        assertNull(WhatIf.halfGone(base, slow, dates[1]))
        // a positive change mirrors it
        val up = WhatIf.Series(dates, listOf(50.0, 51.0, 50.8, 50.5, 50.4), List(5) { 0.0 })
        assertEquals(dates[3], WhatIf.halfGone(base, up, dates[1]))
    }

    @Test fun consequenceGivesDatedValuesAgainstThePlan() {
        val dates = (0..40).map { today.plusDays(it.toLong()) }
        val base = WhatIf.Series(dates, List(41) { 50.0 }, List(41) { 50.0 })
        val sc = WhatIf.Scenario(WhatIf.Kind.SKIP_TODAY, "t", "s", emptyMap(), emptyList(), emptyMap(), dates[1])
        // a 0.7 dent fading 2.35 % a day
        val dent = WhatIf.Series(dates, dates.indices.map { if (it == 0) 50.0 else 50.0 - 0.7 * exp(-(it - 1) / 42.0) }, List(41) { 50.0 })
        val madeUp = dates[6] to WhatIf.Series(dates, dates.indices.map { if (it < 6) dent.ctl[it] else 50.0 + 0.05 * exp(-(it - 6) / 42.0) }, List(41) { 50.0 })
        val t = WhatIf.consequence(sc, base, dent, today, null, key = dates[12], keyLabel = "TT", madeUp = madeUp)
        val lines = t.split("\n")
        assertEquals("Tue 8 Dec: Fitness 49.3 instead of 50.0 (\u22120.7)", lines[0])
        assertTrue(lines[1], lines[1].startsWith("TT Sat 19 Dec: 49.") && lines[1].endsWith("instead of 50.0 (\u22120.5)"))
        assertEquals("Run it by Sun 13 Dec and the difference is gone.", lines[2])
        assertTrue(lines[3], lines[3].startsWith("Fades below 0.5 by "))
        // too big to make up in one go, and never under 0.5 within the plan
        val big = WhatIf.Series(dates, dates.indices.map { if (it == 0) 50.0 else 45.5 + it * 0.02 }, List(41) { 50.0 })
        val bigMade = dates[6] to WhatIf.Series(dates, dates.indices.map { if (it < 6) big.ctl[it] else 49.4 }, List(41) { 50.0 })
        val b = WhatIf.consequence(sc, base, big, today, WeekOutlook.State.AT_RISK, madeUp = bigMade).split("\n")
        assertTrue(b[0], b[0].startsWith("Tue 8 Dec: Fitness 45.5 instead of 50.0 (\u22124.5)"))
        assertTrue(b[1], b[1].startsWith("Tue 22 Dec: "))
        assertEquals("Too much to make up in a week.", b[2])
        assertTrue(b[3], b[3].startsWith("Still \u2212") && b[3].endsWith(" on Sat 16 Jan."))
        assertEquals("Streak at risk.", b[4])
        // tiny
        val tiny = WhatIf.Series(dates, dates.indices.map { if (it == 0) 50.0 else 49.95 }, List(41) { 50.0 })
        assertEquals("No change you'd see: Fitness stays within 0.1 of plan.", WhatIf.consequence(sc, base, tiny, today, null))
    }

    @Test fun doublesPageReadsTheDayAfterTheDouble() {
        val d = today.plusDays(3)
        val items = listOf(run("AM SubT", 80, d, start = "07:00:00"), run("PM easy", 25, d, secs = 2400, start = "17:00:00"))
        val s = snap(plan(3 to 105.0), items)
        assertEquals(d.plusDays(1), WhatIf.scenario(WhatIf.Kind.AS_PLANNED, WhatIf.Input(s, today))!!.afterDay)
    }

    @Test fun minDropsDoublesAndOneEasyRunPerWeek() {
        val dbl = today.plusDays(2)
        val items = listOf(
            run("Easy", 30, today.plusDays(1)),
            run("AM SubT", 80, dbl, start = "07:00:00"), run("PM easy", 25, dbl, secs = 2400, start = "17:00:00"),
            run("Easy 2", 30, today.plusDays(3)),
            run("Easy", 30, today.plusDays(8)),
        )
        val s = snap(plan(1 to 30.0, 2 to 105.0, 3 to 30.0, 8 to 30.0), items)
        val m = WhatIf.minLoads(s, today)!!
        assertEquals("the first easy run of the week is missed", 0.0, m[today.plusDays(1)]!!, 0.5)
        assertEquals("the double's 2nd run is dropped, the 1st stays", 80.0, m[dbl]!!, 0.5)
        assertEquals("only one easy run a week", 30.0, m[today.plusDays(3)]!!, 0.5)
        assertEquals("and one the next week", 0.0, m[today.plusDays(8)]!!, 0.5)
        val min = WhatIf.minFitness(s, today)!!
        val base = WhatIf.simulate(s, today, WhatIf.baseLoads(s, today), today.plusDays(80))!!
        assertTrue(min[today.plusDays(40).toString()]!! < base.ctlOn(today.plusDays(40))!!)
        assertNull("today is not in the Min line", min[today.toString()])
    }

    @Test fun noMinLineWhenNothingWouldChange() {
        val s = snap(plan(1 to 70.0), listOf(run("SubT", 70, today.plusDays(1))))
        assertNull(WhatIf.minLoads(s, today))
        assertNull(WhatIf.minFitness(s, today))
    }

    @Test fun everyPageHasAShortButtonLabel() {
        for (k in WhatIf.Kind.entries) assertTrue(k.name, k.chip.isNotBlank() && k.chip.length <= 12)
    }
}
