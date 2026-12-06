package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Gym page feedback (backlog 5 Dec items 1 to 6) and the compounds that re-plan every day (backlog 6 Dec): never step down, the lighter-week card
 * only from the last 28 days, push heavy after 21 days, the planner seeded by the last done compound, ranges, trend series and all-set muscle counts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GymFeedbackTest {
    private fun s(w: Double, r: Int, rpe: Double? = null) = Gym.SetLog("normal", w, r, rpe)
    private val utc = ZoneId.of("UTC")

    // ---------------------------------------------------------------- 5. never step down

    @Test fun lighterTopSetKeepsThePreviousBestAsTheTarget() {
        val hist = listOf(listOf(s(305.0, 8), s(305.0, 8)))
        val r = GymOverload.assess("Back Extension", listOf(s(295.0, 8), s(295.0, 8)), hist)
        assertTrue(r.text, r.text.startsWith("↓ lighter than last time (305)"))
        assertTrue(r.text, r.text.contains("target stays 305") && !r.text.contains("new target"))
        assertEquals(305.0, r.next!!, 0.01)
        assertFalse(r.overloaded)
    }

    @Test fun targetAfterALighterSessionIsStillTheBest() {
        val t = GymRules.targetFor("Back Extension", listOf(listOf(s(305.0, 8), s(305.0, 8)), listOf(s(295.0, 8), s(295.0, 8))))!!
        assertEquals(305.0, t.weight, 0.01)
        // a heavier latest session still moves the target on as before
        assertTrue(GymRules.targetFor("Back Extension", listOf(listOf(s(295.0, 12), s(295.0, 12)), listOf(s(305.0, 12), s(305.0, 12))))!!.weight > 305.0)
        // and today's lighter set after that: the top of the range is not today's weight
        val r = GymOverload.assess("Back Extension", listOf(s(295.0, 8), s(295.0, 8)), listOf(listOf(s(305.0, 8), s(305.0, 8)), listOf(s(295.0, 8), s(295.0, 8))))
        assertTrue(r.rangeHi!! >= 305.0)
    }

    // ---------------------------------------------------------------- 6. lighter week: only recent lifts, push for stale ones

    private val today = LocalDate.of(2026, 12, 3)
    private fun sess(d: String, l: Gym.Lift, w: Double, reps: Int) = GymDeload.LiftSession(LocalDate.parse(d), l, listOf(s(w, reps)), false)
    private fun input(sessions: List<GymDeload.LiftSession>) = GymDeload.Input(today, sessions, emptyList(), emptyList(), emptyMap(), emptyList(), emptyList())

    @Test fun staleSessionsAreNoLighterWeekSignalAndGetAPushLine() {
        // three flat squat sessions, the last 44 days ago: not a signal, and no lighter week
        val old = listOf(sess("2026-10-01", Gym.Lift.SQUAT, 145.0, 5), sess("2026-10-10", Gym.Lift.SQUAT, 145.0, 5), sess("2026-10-20", Gym.Lift.SQUAT, 145.0, 5))
        val o = GymDeload.evaluate(input(old))
        assertEquals(GymDeload.Kind.PUSH, o.kind)
        assertEquals(listOf("Squat last done 6 weeks ago: go for a heavy double"), o.signals)
        assertNull(o.from)
    }

    @Test fun recentFlatLiftStillSuggestsALighterWeekButNeverFromTheStaleOne() {
        val flatDeadlift = listOf(sess("2026-11-10", Gym.Lift.DEADLIFT, 175.0, 5), sess("2026-11-19", Gym.Lift.DEADLIFT, 175.0, 5), sess("2026-11-28", Gym.Lift.DEADLIFT, 175.0, 5))
        val staleSquat = listOf(sess("2026-10-01", Gym.Lift.SQUAT, 145.0, 5), sess("2026-10-10", Gym.Lift.SQUAT, 145.0, 5), sess("2026-10-20", Gym.Lift.SQUAT, 145.0, 5))
        val o = GymDeload.evaluate(input(flatDeadlift + staleSquat))
        assertEquals(GymDeload.Kind.LIGHT, o.kind)
        assertEquals(1, o.signals.size); assertTrue(o.signals[0].startsWith("Deadlift"))
        assertEquals(listOf(Gym.Lift.SQUAT), o.push.map { it.lift })
    }

    @Test fun pushNeedsThreeWeeksAndAnEarlierSession() {
        assertTrue(GymDeload.stale(listOf(sess("2026-11-13", Gym.Lift.SQUAT, 145.0, 5)), today).isEmpty())   // 20 days
        val st = GymDeload.stale(listOf(sess("2026-11-12", Gym.Lift.SQUAT, 145.0, 5)), today)               // 21 days
        assertEquals("Squat last done 3 weeks ago: go for a heavy double", st.single().text)
        assertTrue("a lift never logged is not stale", GymDeload.stale(emptyList(), today).isEmpty())
        // 28 days back is still inside the signal window, 29 is not
        val three = listOf(sess("2026-11-05", Gym.Lift.SQUAT, 145.0, 5), sess("2026-11-10", Gym.Lift.SQUAT, 145.0, 5), sess("2026-11-15", Gym.Lift.SQUAT, 145.0, 5))
        assertEquals(GymDeload.Kind.LIGHT, GymDeload.evaluate(input(three)).kind)
        val tooOld = listOf(sess("2026-11-04", Gym.Lift.SQUAT, 145.0, 5)) + three.drop(1)
        assertFalse(GymDeload.evaluate(input(tooOld)).kind == GymDeload.Kind.LIGHT)
    }

    // ---------------------------------------------------------------- 7. compounds re-plan from the last done one

    private val d0 = LocalDate.of(2026, 12, 6) // a Sunday

    private fun days(runs: Map<LocalDate, Gym.RunKind>, n: Int = 30) =
        (0 until n).map { val d = d0.plusDays(it.toLong()); Gym.DayIn(d, runs[d] ?: Gym.RunKind.NONE, true) }

    private val hardDays = mapOf(
        d0 to Gym.RunKind.SUBT, d0.plusDays(2) to Gym.RunKind.SUBT, d0.plusDays(6) to Gym.RunKind.LONG, d0.plusDays(9) to Gym.RunKind.SUBT, d0.plusDays(13) to Gym.RunKind.LONG,
        d0.plusDays(1) to Gym.RunKind.EASY, d0.plusDays(3) to Gym.RunKind.EASY,
    )

    @Test fun overdueCompoundTakesTodaysHardRunEvenWithAPlannedOneTwoDaysLater() {
        // last done compound 5 weeks ago; the old plan had "Gym · Compound · Squat" on Tue 8, which must not block today
        val plan = Gym.planCompounds(days(hardDays), mapOf(d0.minusDays(35) to Gym.Lift.SQUAT), emptyMap(), d0, d0.plusDays(29), prefer = mapOf(d0.plusDays(2) to Gym.Lift.SQUAT))
        assertTrue("today is the compound", plan.containsKey(d0))
        assertFalse("Tue 8 is isometric again", plan.containsKey(d0.plusDays(2)))
        val dates = plan.keys.sorted()
        for (i in 1 until dates.size) assertTrue("7 days apart", ChronoUnit.DAYS.between(dates[i - 1], dates[i]) >= Gym.MIN_GAP)
        assertTrue("the next one waits for a hard run 7+ days on", plan.containsKey(d0.plusDays(9)))
    }

    @Test fun noCompoundInSixtyDaysMeansTheFirstEligibleDayToday() {
        val plan = Gym.planCompounds(days(hardDays), emptyMap(), emptyMap(), d0, d0.plusDays(29))
        assertEquals(d0, plan.keys.minOrNull())
    }

    @Test fun lastDoneCompoundKeepsTheSpacing() {
        // done 3 days ago: nothing today or on Tue 8; the first one is the long run 9 days after it
        val plan = Gym.planCompounds(days(hardDays), mapOf(d0.minusDays(3) to Gym.Lift.DEADLIFT), emptyMap(), d0, d0.plusDays(29))
        assertFalse(plan.containsKey(d0)); assertFalse(plan.containsKey(d0.plusDays(2)))
        assertEquals(d0.plusDays(6), plan.keys.minOrNull())
    }

    @Test fun compoundFollowsItsHardRunWhenTheRunMovesToTomorrow() {
        val moved = hardDays - d0 + (d0.plusDays(1) to Gym.RunKind.SUBT)
        val plan = Gym.planCompounds(days(moved), mapOf(d0.minusDays(35) to Gym.Lift.SQUAT), emptyMap(), d0, d0.plusDays(29))
        assertFalse(plan.containsKey(d0)); assertTrue(plan.containsKey(d0.plusDays(1)))
        // the run stays today (done or still planned): the compound stays with it
        val stays = Gym.planCompounds(days(hardDays), mapOf(d0.minusDays(35) to Gym.Lift.SQUAT), emptyMap(), d0, d0.plusDays(29))
        assertTrue(stays.containsKey(d0))
    }

    @Test fun aCompoundDoneTodayIsKeptAndSeedsTheSpacing() {
        val plan = Gym.planCompounds(days(hardDays), mapOf(d0 to Gym.Lift.PRESS), emptyMap(), d0, d0.plusDays(29))
        assertEquals(Gym.Lift.PRESS, plan[d0])
        assertTrue(plan.keys.filter { it != d0 }.minOrNull()!! >= d0.plusDays(7))
    }

    @Test fun anIsometricAlreadyDoneTodayBlocksTheCompoundAndRaceRulesStillApply() {
        val blocked = Gym.planCompounds(days(hardDays), emptyMap(), emptyMap(), d0, d0.plusDays(29), blocked = setOf(d0))
        assertFalse(blocked.containsKey(d0)); assertEquals(d0.plusDays(2), blocked.keys.minOrNull())
        // a race 5 days out: no compound in the 7 days before it, so today and Tue 8 are out
        val race = Gym.planCompounds(days(hardDays + (d0.plusDays(5) to Gym.RunKind.RACE)), emptyMap(), emptyMap(), d0, d0.plusDays(29))
        assertFalse(race.containsKey(d0)); assertFalse(race.containsKey(d0.plusDays(2)))
    }

    @Test fun thePlannedEventsLiftIsKeptWhenThePlannerPicksThatDay() {
        val plan = Gym.planSessions(days(hardDays), mapOf(d0.minusDays(35) to Gym.Lift.SQUAT), emptyMap(), d0, d0.plusDays(29), prefer = mapOf(d0 to Gym.Lift.BENCH))
        assertEquals(Gym.Kind.COMPOUND, plan[d0]!!.kind); assertEquals(Gym.Lift.BENCH, plan[d0]!!.lift)
    }

    // ---------------------------------------------------------------- 1, 2, 4: ranges, trend series, all-set muscle counts

    private fun hs(lb: Double, reps: Int, rpe: Double? = 8.0, type: String = "normal") = HevySet(type, Gym.lbToKg(lb), reps, rpe, null)
    private fun workout(id: String, day: LocalDate, title: String, sets: List<HevySet>) =
        HevyWorkout(id, "W", day.atTime(12, 0).atZone(utc).toInstant(), day.atTime(12, 30).atZone(utc).toInstant(), listOf(HevyExercise(title, "t-$title", sets)))

    @Test fun rangeWindowsAndDateLabels() {
        val all = (0 until 20).map { workout("w$it", LocalDate.of(2026, 10, 1).plusDays(it * 3L), "Chest Press (Machine)", listOf(hs(100.0, 10))) }
        val st = GymOverload.stats(all, utc)
        assertEquals(12..19, GymOverload.window(st, GymOverload.Range.S8, 19))
        assertEquals(2..9, GymOverload.window(st, GymOverload.Range.S8, 9))
        assertEquals(20, GymOverload.window(st, GymOverload.Range.ALL, 5).count())
        assertEquals(10, GymOverload.window(st, GymOverload.Range.W4, 19).count())
        assertEquals(0..1, GymOverload.window(st, GymOverload.Range.S8, 0))
        assertEquals("Nov 7", GymOverload.dateLabel(LocalDate.of(2026, 11, 7)))
    }

    @Test fun seriesHasARollingAverageAndAnOverallAverage() {
        val today = LocalDate.of(2026, 12, 5) // Saturday, the week of Mon Nov 30
        // 2000 lb in each of the four weeks from Nov 2, 4000 in the current week
        val all = listOf(LocalDate.of(2026, 11, 3), LocalDate.of(2026, 11, 10), LocalDate.of(2026, 11, 17), LocalDate.of(2026, 11, 24)).mapIndexed { i, d ->
            workout("w$i", d, "Chest Press (Machine)", listOf(hs(100.0, 10), hs(100.0, 10)))
        } + workout("cur", LocalDate.of(2026, 12, 3), "Chest Press (Machine)", List(4) { hs(100.0, 10) })
        val st = GymOverload.stats(all, utc)
        val ser = GymOverload.weeklySeries(st, today, GymOverload.Metric.VOLUME, 6)
        assertEquals(6, ser.buckets.size)
        assertEquals(2000.0, ser.average!!, 0.01)                // four full weeks; the partial week is left out
        assertNull("before the first session there is no trend", ser.trend[0])
        assertEquals(2000.0, ser.trend[4]!!, 0.01)               // the week of Nov 23: average of the four full weeks
        assertNull("the partial current week has no trend point", ser.trend[5])
        val back = GymOverload.weeklySeries(st, today, GymOverload.Metric.VOLUME, 6, back = 1)
        assertEquals(ser.buckets[4].start, back.buckets.last().start)
        assertEquals(2000.0, back.average!!, 0.01)
        val mo = GymOverload.monthlySeries(st, today, GymOverload.Metric.WORK, 6)
        assertEquals("Dec", mo.buckets.last().label); assertNull(mo.trend.last()); assertEquals(8.0, mo.average!!, 0.01)
    }

    @Test fun muscleGroupsCountAllSetsAndKnowArms() {
        val day = LocalDate.of(2026, 11, 10)
        val w = listOf(
            workout("a", day, "Bicep Curl (Dumbbell)", listOf(hs(20.0, 12, null, "warmup"), hs(30.0, 10), hs(30.0, 10))),
            workout("b", day.plusDays(2), "Triceps Pushdown (Cable)", listOf(hs(40.0, 12), hs(40.0, 12), hs(40.0, 1, null))),
        )
        val p = GymOverload.period(LocalDate.of(2026, 12, 3))
        val t = GymOverload.tally(w, p.from, p.to, emptyMap(), utc)
        assertEquals(3, t.sets[GymOverload.Group.BICEPS]); assertEquals(2, t.work[GymOverload.Group.BICEPS]); assertEquals(1, t.warm[GymOverload.Group.BICEPS])
        assertEquals(3, t.sets[GymOverload.Group.TRICEPS]); assertEquals(2, t.work[GymOverload.Group.TRICEPS]); assertEquals(1, t.holds[GymOverload.Group.TRICEPS])
        val rows = GymOverload.muscleRows(t, p, GymOverload.Group.entries.associateWith { it.aim })
        assertEquals(10, rows.size)
        val bi = rows.first { it.group == GymOverload.Group.BICEPS }
        assertEquals(3 / p.weeks, bi.perWeek, 1e-6); assertEquals(2 / p.weeks, bi.workPerWeek, 1e-6); assertEquals(1 / p.weeks, bi.warmPerWeek, 1e-6)
        assertEquals(8, GymOverload.Group.BICEPS.aim); assertEquals(8, GymOverload.Group.TRICEPS.aim)
        // month paging: back = 1 is the whole month before
        val earlier = GymOverload.period(LocalDate.of(2026, 12, 3), 1)
        assertEquals("October", earlier.label); assertEquals(LocalDate.of(2026, 10, 31), earlier.to)
        assertEquals(0, GymOverload.periodsBack(w, LocalDate.of(2026, 12, 3), utc))
    }
}
