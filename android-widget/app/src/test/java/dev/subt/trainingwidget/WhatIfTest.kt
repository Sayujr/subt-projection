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

    /** Steady 50-a-day history, then [plan] loads (today's is what is still to do) projected like the app does. */
    private fun snap(plan: Map<LocalDate, Double>, items: List<Workout>, doubles: List<PlannedDouble> = emptyList(), races: List<Race> = emptyList(), end: Int = 80): Snapshot {
        val k7 = 1 - exp(-1.0 / 7)
        var c = 50.0; var a = 50.0
        val days = (60 downTo 0).map { Day(today.minusDays(it.toLong()).toString(), 50.0, 50.0) }
        val rest = plan[today] ?: 0.0
        c += rest * kc; a += rest * k7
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
        val s = snap(pl, emptyList())
        val b = WhatIf.baseLoads(s, today)
        assertEquals(40.0, b[today]!!, 0.01)
        assertEquals(60.0, b[today.plusDays(1)]!!, 0.2)
        assertEquals(0.0, b[today.plusDays(2)]!!, 0.2)
        assertEquals(85.0, b[today.plusDays(3)]!!, 0.2)
        assertEquals(50.0, b[today.plusDays(30)]!!, 0.2)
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
        // the Fitness gap fades over weeks and closes under 0.3 eventually
        val g = WhatIf.gap(base, alt, sc.afterDay)
        assertTrue(g is WhatIf.Gap.Closes)
        assertTrue((g as WhatIf.Gap.Closes).days in 20..60)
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
        assertEquals(today.plusDays(5), sc.afterDay)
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
}
