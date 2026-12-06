package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Set roles, progression per exercise, weight bars, compound push mode and the lighter gym week (backlog 3 and 4 Dec). Pure rules, no Android. */
class GymRulesTest {
    private fun s(w: Double, r: Int, rpe: Double?, type: String = "normal") = Gym.SetLog(type, w, r, rpe)

    // ---------------------------------------------------------------- set roles

    @Test fun unmarkedWarmupsAreFoundByRpeOrByWeightAtTheStart() {
        // no RPE: 95 and 120 are under 85% of the day's top multi-rep weight (145 -> 123.25) and at the start
        val a = GymRules.roles(listOf(s(95.0, 5, null), s(120.0, 3, null), s(145.0, 5, null), s(145.0, 5, null)), true)
        assertEquals(listOf(GymRules.Role.WARMUP, GymRules.Role.WARMUP, GymRules.Role.WORK, GymRules.Role.WORK), a)
        // 125 is above 85% of 145: work
        assertEquals(GymRules.Role.WORK, GymRules.roles(listOf(s(125.0, 3, null), s(145.0, 5, null)), true)[0])
        // RPE 6.5 or lower with a harder set after it is a warm-up
        val b = GymRules.roles(listOf(s(100.0, 8, 6.0), s(145.0, 5, 8.0), s(145.0, 5, 8.5)), true)
        assertEquals(GymRules.Role.WARMUP, b[0]); assertEquals(GymRules.Role.WORK, b[1])
        // an easy last set (nothing harder after it) stays work, so RIR 4+ can still be read from it
        val c = GymRules.roles(listOf(s(100.0, 12, 7.0), s(100.0, 12, 6.0)), false)
        assertEquals(listOf(GymRules.Role.WORK, GymRules.Role.WORK), c)
        // marked warm-up in Hevy
        assertEquals(GymRules.Role.WARMUP, GymRules.roles(listOf(s(145.0, 5, 8.0, "warmup"), s(145.0, 5, 8.0)), true)[0])
        // a set in the middle of the exercise under 85% is not a warm-up when there is no RPE (only the start counts)
        assertEquals(GymRules.Role.WORK, GymRules.roles(listOf(s(145.0, 5, 8.0), s(100.0, 10, null)), false)[1])
    }

    @Test fun heavyDoublesAreWorkAndHoldsAreHolds() {
        val r = GymRules.roles(listOf(s(95.0, 5, null), s(145.0, 5, 8.0), s(145.0, 5, 8.0), s(160.0, 2, 10.0)), true)
        assertEquals(listOf(GymRules.Role.WARMUP, GymRules.Role.WORK, GymRules.Role.WORK, GymRules.Role.WORK), r)
        assertEquals("a heavy single at RPE 8 on a compound is work", GymRules.Role.WORK, GymRules.roles(listOf(s(180.0, 1, 8.0)), true)[0])
        val iso = GymRules.roles(listOf(s(175.0, 12, 8.0), s(175.0, 12, 8.5), s(125.0, 1, null)), false)
        assertEquals(listOf(GymRules.Role.WORK, GymRules.Role.WORK, GymRules.Role.HOLD), iso)
        val timed = GymRules.roles(listOf(s(175.0, 12, 8.0), Gym.SetLog("normal", 100.0, 0, null, 30)), false)
        assertEquals(GymRules.Role.HOLD, timed[1])
        val sp = GymRules.split(listOf(s(95.0, 5, null), s(145.0, 5, 8.0), s(160.0, 2, 10.0)), true)
        val (rep, tops) = GymRules.splitTop(sp.work)
        assertEquals(1, rep.size); assertEquals(160.0, tops.single().weightLb, 0.0)
        assertEquals("back-off sets stay in the work list", 3, GymRules.split(listOf(s(100.0, 10, 8.0), s(100.0, 10, 8.0), s(80.0, 12, 9.0)), false).work.size)
        assertEquals("progression uses the top weight", 2, GymRules.topWeightSets(listOf(s(100.0, 10, 8.0), s(100.0, 10, 8.0), s(80.0, 12, 9.0))).size)
    }

    // ---------------------------------------------------------------- progression

    @Test fun bigLegMachinesUseTheRirTable() {
        fun next(rpe: Double?, reps: Int = 12) = GymRules.nextTarget(GymRules.ExKind.BIG_LEG, listOf(s(175.0, reps, 8.0), s(175.0, reps, rpe)), 5.0)!!.next
        assertEquals("RIR 3 is +1 step", 180.0, next(7.0), 0.0)
        assertEquals("RIR 4 is +2 steps", 185.0, next(6.0), 0.0)
        assertEquals("RIR 2 holds", 175.0, next(8.0), 0.0)
        assertEquals("RIR 1 holds", 175.0, next(9.0), 0.0)
        assertEquals("the RIR table does not need 10 reps", 180.0, next(7.0, reps = 8), 0.0)
        assertEquals(GymRules.ExKind.BIG_LEG, GymRules.kindOf("Seated Leg Curl (Machine)"))
        assertEquals(GymRules.ExKind.BIG_LEG, GymRules.kindOf("Glute Drive (Machine)"))
        assertEquals(GymRules.ExKind.SMALL, GymRules.kindOf("Standing Calf Raise (Machine)"))
        assertEquals(GymRules.ExKind.COMPOUND, GymRules.kindOf("Squat (Barbell)"))
    }

    @Test fun smallExercisesUseDoubleProgressionToTen() {
        fun next(reps: Int, rpe: Double?) = GymRules.nextTarget(GymRules.ExKind.SMALL, listOf(s(30.0, reps, 8.0), s(30.0, reps, rpe)), 5.0)!!.next
        assertEquals("all sets 10+ reps: +1 step", 35.0, next(10, 8.0), 0.0)
        assertEquals("last set RPE 7: +2 steps", 40.0, next(10, 7.0), 0.0)
        assertEquals("under 10 reps: stay", 30.0, next(9, 7.0), 0.0)
        assertEquals("12 reps is past the target of 10", 35.0, next(12, 8.5), 0.0)
        assertEquals("one set is not enough to step", 30.0, GymRules.nextTarget(GymRules.ExKind.SMALL, listOf(s(30.0, 12, 7.0)), 5.0)!!.next, 0.0)
    }

    @Test fun noRpeOnTheLastSetFallsBackToDoubleProgressionForEveryExercise() {
        // big leg machine, last set has no RPE: RIR table is not used
        assertEquals(180.0, GymRules.nextTarget(GymRules.ExKind.BIG_LEG, listOf(s(175.0, 10, null), s(175.0, 10, null)), 5.0)!!.next, 0.0)
        assertEquals("reps short: stay", 175.0, GymRules.nextTarget(GymRules.ExKind.BIG_LEG, listOf(s(175.0, 8, 7.0), s(175.0, 8, null)), 5.0)!!.next, 0.0)
        // the assumed 7 never makes it +2
        assertEquals(35.0, GymRules.nextTarget(GymRules.ExKind.SMALL, listOf(s(30.0, 10, null), s(30.0, 12, null)), 5.0)!!.next, 0.0)
    }

    @Test fun neverStepsDownAndHoldsAreNotProgressed() {
        // target was 100, the user lifted 95 x 8: the new target is 95, not lower and not 100
        val p = GymRules.nextTarget(GymRules.ExKind.SMALL, listOf(s(95.0, 8, 8.0), s(95.0, 8, 8.5)), 5.0)!!
        assertEquals(95.0, p.next, 0.0); assertEquals(0, p.steps)
        val t = GymRules.targetFor("Lat Pulldown (Cable)", listOf(listOf(s(100.0, 12, 8.0), s(100.0, 12, 8.0), s(75.0, 1, null))))!!
        assertEquals("holds keep their own target", 75.0, t.holdWeight!!, 0.0)
        assertEquals("10+ reps at 100: next 105", 105.0, t.weight, 0.0)
        val h = GymRules.targetFor("Plank", listOf(listOf(s(0.0, 1, null))))
        assertNotNull(h); assertEquals("a holds-only exercise keeps its hold", h!!.weight, h.holdWeight!!, 0.0)
        // step learned from the logs: 2.5 jumps
        val t2 = GymRules.targetFor("Preacher Curl (Machine)", listOf(listOf(s(30.0, 10, 8.0), s(30.0, 10, 8.0)), listOf(s(32.5, 10, 8.0), s(32.5, 10, 8.0))))!!
        assertEquals(2.5, t2.step, 0.0); assertEquals(35.0, t2.weight, 0.0)
        assertNull(GymRules.targetFor("Squat (Barbell)", listOf(listOf(s(145.0, 5, 8.0)))))
    }

    @Test fun noHistoryGivesAnEstimateFromTheClosestMachineOrE1rm() {
        val known = mapOf("Seated Leg Curl (Machine)" to GymRules.ExTarget(175.0, null, false, "", 5.0, 12))
        val e = GymRules.estimate("Lying Leg Curl (Machine)", known, emptyMap())
        assertTrue(e.estimated); assertEquals(175.0, e.weight, 0.0); assertTrue(e.basis.contains("Seated Leg Curl"))
        val f = GymRules.estimate("Cable Fly", emptyMap(), mapOf(Gym.Lift.BENCH to 143.0))
        assertTrue(f.estimated); assertEquals(35.0, f.weight, 0.0)
        assertNull(GymRules.closest("Cable Fly", listOf("Seated Leg Curl (Machine)")))
    }

    // ---------------------------------------------------------------- weight bar

    @Test fun weightBarVerdicts() {
        // Wed 2 Dec: Lat Pulldown target 100, avg 110 max 120 -> over
        assertEquals(Gym.Verdict.RED, GymRules.weightVerdict(110.0, 120.0, 100.0))
        assertEquals(Gym.Verdict.GREEN, GymRules.weightVerdict(100.0, 100.0, 100.0))
        assertEquals(Gym.Verdict.GREEN, GymRules.weightVerdict(97.5, 100.0, 100.0))
        assertEquals(Gym.Verdict.AMBER, GymRules.weightVerdict(90.0, 95.0, 100.0))
        assertEquals("a single set above the target is red even when the average is fine", Gym.Verdict.RED, GymRules.weightVerdict(98.0, 105.0, 100.0))
        assertEquals("over target", GymRules.weightWord(Gym.Verdict.RED))
        assertEquals("RPE avg 8.5 · max 9 · hard", GymRules.rpeText(8.5, 9.0, false, 7.0, 8.5))
        assertEquals("RPE avg 7* · max 7*", GymRules.rpeText(7.0, 7.0, true, 7.0, 8.5))
    }

    // ---------------------------------------------------------------- compounds, push mode

    @Test fun heavyDoubleAtRpe10RaisesTheTrainingMax() {
        assertEquals(160.0 / 0.955, Gym.e1rm(160.0, 2, 10.0)!!, 0.01)
        assertEquals("160 x 2 at RPE 9 is the 174 lb e1RM", 173.5, Gym.e1rm(160.0, 2, 9.0)!!, 0.1)
        val st = Gym.TmState(140.0, "2026-11-01", 160.0, 0)
        val sets = listOf(s(95.0, 5, null), s(115.0, 5, 7.0), s(115.0, 5, 7.5), s(115.0, 5, 8.0), s(160.0, 2, 10.0))
        val (n, note) = Gym.advance(st, "2026-12-01", sets, Gym.Lift.SQUAT)
        assertEquals(150.0, n.tm, 0.0); assertTrue(note!!, note.contains("up to 150")); assertEquals(1, n.times)
        assertTrue("best e1RM is kept", n.best >= 167.0)
    }

    @Test fun noRpeStepsByWeightAndMissedRepsRepeat() {
        val st = Gym.TmState(180.0, "2026-11-01", 200.0, 0)   // planned 3x5 @ 145
        val done = listOf(s(145.0, 5, null), s(145.0, 5, null), s(145.0, 5, null))
        assertEquals(185.0, Gym.advance(st, "2026-12-01", done, Gym.Lift.SQUAT).first.tm, 0.0)
        val missed = listOf(s(145.0, 5, null), s(145.0, 5, null), s(145.0, 4, null))
        assertEquals("missed reps repeat", 180.0, Gym.advance(st, "2026-12-01", missed, Gym.Lift.SQUAT).first.tm, 0.0)
        assertEquals("deadlift +10 while under 200", 190.0, Gym.advance(st, "2026-12-01", done, Gym.Lift.DEADLIFT).first.tm, 0.0)
        val big = Gym.TmState(300.0, "2026-11-01", 300.0, 0)   // planned @ 240: no +10 above 200
        assertEquals(305.0, Gym.advance(big, "2026-12-01", listOf(s(240.0, 5, null), s(240.0, 5, null), s(240.0, 5, null)), Gym.Lift.DEADLIFT).first.tm, 0.0)
    }

    @Test fun everyCompoundDayPlansATopDoubleAfterTheWorkSets() {
        val p = Gym.workPlan(157.5, 0)
        assertEquals("3×5 @ 125 lb", p.text); assertEquals(160.0, p.topWeight!!, 0.0)
        assertEquals("then 1 top double @ 160 lb, RPE 9–10", p.topText)
        assertNull("the single day is the top set already", Gym.workPlan(157.5, 3).topWeight)
        assertNull(Gym.techniquePlan(p).topWeight); assertNull(Gym.lightPlan(157.5).topWeight)
        val d = Gym.compoundDescription(Gym.Session(LocalDate.of(2026, 12, 5), Gym.Kind.COMPOUND, Gym.Lift.SQUAT), p, 0)
        assertTrue(d, d.contains("Top: 1×2 @ 160 lb")); for (l in d.lines()) assertTrue(l, l.length < 60)
        val lt = Gym.compoundDescription(Gym.Session(LocalDate.of(2026, 12, 5), Gym.Kind.COMPOUND, Gym.Lift.SQUAT, light = true), Gym.lightPlan(157.5), 0)
        assertTrue(lt, lt.contains("2×3 @ 125 lb") && !lt.contains("Top:") && lt.startsWith("Lighter week"))
        val iso = Gym.isoDescription(Gym.ISO_SLOTS.map { it.defaultLb }, light = true)
        assertTrue(iso, iso.contains("1×12 @") && !iso.contains("2×12"))
        assertTrue(Gym.loadFor(Gym.Session(LocalDate.of(2026, 12, 5), Gym.Kind.COMPOUND, Gym.Lift.SQUAT, light = true), 30) < 60)
    }

    // ---------------------------------------------------------------- lighter gym week

    private fun sess(d: String, l: Gym.Lift, w: Double, reps: Int, rpe: Double? = null, missed: Boolean = false) =
        GymDeload.LiftSession(LocalDate.parse(d), l, listOf(s(w, reps, rpe)), missed)

    private fun wd(date: String, ctl: Double, atl: Double) = Day(date, ctl, atl)
    private val today = LocalDate.of(2026, 12, 3)
    private fun input(sessions: List<GymDeload.LiftSession> = emptyList(), days: List<Day> = emptyList(), last: List<Double> = emptyList(),
                      planned: Map<LocalDate, Double> = emptyMap(), races: List<Pair<LocalDate, String>> = emptyList(), tts: List<LocalDate> = emptyList()) =
        GymDeload.Input(today, sessions, days, last, planned, races, tts)

    @Test fun liftingSignals() {
        val flat = listOf(sess("2026-11-10", Gym.Lift.SQUAT, 145.0, 5), sess("2026-11-19", Gym.Lift.SQUAT, 145.0, 5), sess("2026-11-28", Gym.Lift.SQUAT, 145.0, 5))
        assertEquals(1, GymDeload.flatE1rm(flat).size); assertTrue(GymDeload.flatE1rm(flat)[0].startsWith("Squat e1RM flat 3 sessions (169, 169, 169)"))
        val up = listOf(sess("2026-11-10", Gym.Lift.SQUAT, 145.0, 5), sess("2026-11-19", Gym.Lift.SQUAT, 150.0, 5), sess("2026-11-28", Gym.Lift.SQUAT, 155.0, 5))
        assertTrue(GymDeload.flatE1rm(up).isEmpty())
        assertTrue("two sessions are not enough", GymDeload.flatE1rm(flat.take(2)).isEmpty())
        val down = listOf(sess("2026-11-10", Gym.Lift.SQUAT, 150.0, 5), sess("2026-11-19", Gym.Lift.SQUAT, 145.0, 5), sess("2026-11-28", Gym.Lift.SQUAT, 140.0, 5))
        assertTrue(GymDeload.flatE1rm(down)[0].contains("down"))
        val harder = listOf(sess("2026-11-10", Gym.Lift.SQUAT, 145.0, 5, 8.0), sess("2026-11-28", Gym.Lift.SQUAT, 145.0, 5, 9.0))
        assertEquals(1, GymDeload.harderSameLoad(harder).size); assertTrue(GymDeload.harderSameLoad(harder)[0].text.contains("145×5 RPE 8 → 9"))
        assertTrue("half an RPE is not enough", GymDeload.harderSameLoad(listOf(sess("2026-11-10", Gym.Lift.SQUAT, 145.0, 5, 8.0), sess("2026-11-28", Gym.Lift.SQUAT, 145.0, 5, 8.5))).isEmpty())
        assertEquals(1, GymDeload.missedTwice(listOf(sess("2026-11-10", Gym.Lift.PRESS, 80.0, 5, missed = true), sess("2026-11-28", Gym.Lift.PRESS, 80.0, 5, missed = true))).size)
        assertTrue(GymDeload.missedTwice(listOf(sess("2026-11-10", Gym.Lift.PRESS, 80.0, 5, missed = true), sess("2026-11-28", Gym.Lift.PRESS, 80.0, 5))).isEmpty())
    }

    @Test fun lightWeekNeedsFlatE1rmOrHarderPlusMissed() {
        val flat = listOf(sess("2026-11-10", Gym.Lift.SQUAT, 145.0, 5), sess("2026-11-19", Gym.Lift.SQUAT, 145.0, 5), sess("2026-11-28", Gym.Lift.SQUAT, 145.0, 5))
        assertEquals(GymDeload.Kind.LIGHT, GymDeload.evaluate(input(flat)).kind)
        val harder = listOf(sess("2026-11-10", Gym.Lift.SQUAT, 145.0, 5, 8.0), sess("2026-11-28", Gym.Lift.SQUAT, 145.0, 5, 9.0),
            sess("2026-11-12", Gym.Lift.DEADLIFT, 175.0, 5, 8.0), sess("2026-11-30", Gym.Lift.DEADLIFT, 175.0, 5, 9.0))
        assertEquals("harder on 2 lifts alone does not suggest", GymDeload.Kind.NONE, GymDeload.evaluate(input(harder)).kind)
        val withMissed = harder + listOf(sess("2026-11-05", Gym.Lift.PRESS, 80.0, 5, missed = true), sess("2026-11-26", Gym.Lift.PRESS, 80.0, 5, missed = true))
        val o = GymDeload.evaluate(input(withMissed))
        assertEquals(GymDeload.Kind.LIGHT, o.kind); assertEquals(3, o.signals.size)
    }

    @Test fun runningSignals() {
        val days = listOf(wd("2026-11-30", 50.0, 56.0), wd("2026-12-01", 50.0, 62.0), wd("2026-12-02", 50.0, 64.0), wd("2026-12-03", 50.0, 61.5))
        val f = GymDeload.lowForm(days, today)!!
        assertTrue(f, f.startsWith("Form below −10 for 3 days") && f.contains("Dec 1–Dec 3"))
        assertNull("one day is not enough", GymDeload.lowForm(listOf(wd("2026-12-02", 50.0, 50.0), wd("2026-12-03", 50.0, 62.0)), today))
        assertNull("a gap breaks the run", GymDeload.lowForm(listOf(wd("2026-12-01", 50.0, 62.0), wd("2026-12-03", 50.0, 62.0)), today))
        assertNull("recovered since", GymDeload.lowForm(listOf(wd("2026-12-01", 50.0, 62.0), wd("2026-12-02", 50.0, 62.0), wd("2026-12-03", 50.0, 52.0)), today))
        val mon = LocalDate.of(2026, 11, 30)
        val last = listOf(300.0, 320.0, 340.0, 340.0)            // average 325
        assertNotNull(GymDeload.bigPlannedWeek(last, mapOf(mon.plusWeeks(1) to 400.0), today))   // 123%
        assertNull(GymDeload.bigPlannedWeek(last, mapOf(mon.plusWeeks(1) to 370.0), today))      // 114%
        assertTrue(GymDeload.bigPlannedWeek(last, mapOf(mon.plusWeeks(1) to 400.0), today)!!.contains("123%"))
        assertNotNull(GymDeload.highFatigue(listOf(wd("2026-12-01", 100.0, 131.0), wd("2026-12-02", 100.0, 135.0)), today))
        assertNull("two hot days in different weeks", GymDeload.highFatigue(listOf(wd("2026-11-26", 100.0, 131.0), wd("2026-12-02", 100.0, 135.0)), today))
        assertNull("1.29 is not 1.3", GymDeload.highFatigue(listOf(wd("2026-12-01", 100.0, 129.0), wd("2026-12-02", 100.0, 129.0)), today))
        val o = GymDeload.evaluate(input(days = days))
        assertEquals(GymDeload.Kind.LIGHT, o.kind)
    }

    @Test fun timingMergesWithRacesTimeTrialsAndRecoveryWeeks() {
        val a = GymDeload.timing(today, listOf(LocalDate.of(2026, 12, 21) to "RACE_A"), emptyList())
        assertEquals(LocalDate.of(2026, 12, 14), a.from); assertEquals(LocalDate.of(2026, 12, 20), a.to)
        val c = GymDeload.timing(today, listOf(LocalDate.of(2026, 12, 21) to "RACE_C"), emptyList())
        assertEquals("a C race does not pull the week", "next week", c.why)
        val far = GymDeload.timing(today, listOf(LocalDate.of(2027, 1, 10) to "RACE_A"), emptyList())
        assertEquals(LocalDate.of(2026, 12, 7), far.from); assertEquals(LocalDate.of(2026, 12, 13), far.to)
        val tt = GymDeload.timing(today, listOf(LocalDate.of(2026, 12, 21) to "RACE_A"), listOf(LocalDate.of(2026, 12, 9)))
        assertEquals(LocalDate.of(2026, 12, 6), tt.from); assertEquals(LocalDate.of(2026, 12, 8), tt.to)
        val rec = GymDeload.timing(today, listOf(LocalDate.of(2026, 12, 5) to "RACE_C"), emptyList())
        assertTrue(rec.why, rec.why.startsWith("recovery week")); assertEquals(LocalDate.of(2026, 12, 7), rec.from)
        val none = GymDeload.timing(today, emptyList(), emptyList())
        assertEquals(LocalDate.of(2026, 12, 7), none.from)
    }

    @Test fun noSignalsMeansNoDeloadAndFreshLegsSuggestATopSetDay() {
        val calm = listOf(wd("2026-12-02", 50.0, 49.0), wd("2026-12-03", 50.0, 48.0))
        assertEquals(GymDeload.Kind.NONE, GymDeload.evaluate(input(days = calm)).kind)
        val fresh = listOf(wd("2026-12-02", 50.0, 44.0), wd("2026-12-03", 50.0, 43.0))
        assertEquals(GymDeload.Kind.TOP_SET, GymDeload.evaluate(input(days = fresh)).kind)
        assertEquals("a race in 10 days keeps it quiet", GymDeload.Kind.NONE, GymDeload.evaluate(input(days = fresh, races = listOf(LocalDate.of(2026, 12, 12) to "RACE_B"))).kind)
        assertEquals("a TT in 5 days keeps it quiet", GymDeload.Kind.NONE, GymDeload.evaluate(input(days = fresh, tts = listOf(LocalDate.of(2026, 12, 8)))).kind)
        val flat = listOf(sess("2026-11-10", Gym.Lift.SQUAT, 145.0, 5), sess("2026-11-19", Gym.Lift.SQUAT, 145.0, 5), sess("2026-11-28", Gym.Lift.SQUAT, 145.0, 5))
        val o = GymDeload.evaluate(input(flat, days = fresh, races = listOf(LocalDate.of(2026, 12, 21) to "RACE_A")))
        assertEquals(GymDeload.Kind.LIGHT, o.kind)
        val line = GymDeload.evidenceLine(o)
        assertTrue(line, line.contains("Squat e1RM flat 3 sessions") && line.contains("race Dec 21 → lighter week Dec 14–Dec 20"))
    }

    // ---------------------------------------------------------------- lighter week card makes sense (6 Dec)

    @Test fun raceAndRecoveryWeeksStayOutOfTheAverage() {
        // Mondays Nov 2, 9, 16, 23: the race on Sun Nov 15 makes Nov 9 the race week and Nov 16 the recovery week
        val last = listOf(300.0, 80.0, 90.0, 320.0)
        val race = listOf(LocalDate.of(2026, 11, 15))
        val dec7 = LocalDate.of(2026, 12, 7)
        assertNotNull("against the dragged-down average 300 looks big", GymDeload.bigPlannedWeek(last, mapOf(dec7 to 300.0), today))
        assertNull("against normal weeks (310) it does not", GymDeload.bigPlannedWeek(last, mapOf(dec7 to 300.0), today, from = dec7, races = race))
        assertEquals(GymDeload.excludedWeeks(race), setOf(LocalDate.of(2026, 11, 9), LocalDate.of(2026, 11, 16)))
    }

    @Test fun runningSignalIsAboutTheLighterWeekOrTheWeekBefore() {
        val last = listOf(300.0, 320.0, 340.0, 340.0)
        val dec7 = LocalDate.of(2026, 12, 7)
        assertNull("a big week two weeks later says nothing", GymDeload.bigPlannedWeek(last, mapOf(LocalDate.of(2026, 12, 21) to 400.0), today, from = dec7))
        val before = GymDeload.bigWeek(last, mapOf(LocalDate.of(2026, 11, 30) to 420.0), today, from = dec7)!!
        assertEquals("the week before the lighter week counts", LocalDate.of(2026, 11, 30), before.monday)
        val o = GymDeload.evaluate(input(last = last, planned = mapOf(dec7 to 400.0)))
        assertEquals(GymDeload.Kind.LIGHT, o.kind)
        assertEquals("your running load is up 23 % next week", o.plain)
    }

    @Test fun lowFormTodayDoesNotJustifyALighterWeekTwoWeeksOut() {
        val days = listOf(wd("2026-11-30", 50.0, 56.0), wd("2026-12-01", 50.0, 62.0), wd("2026-12-02", 50.0, 64.0), wd("2026-12-03", 50.0, 61.5))
        val near = GymDeload.evaluate(input(days = days))
        assertEquals(GymDeload.Kind.LIGHT, near.kind); assertTrue(near.plain, near.plain.startsWith("you have been run down for 3 days"))
        val far = GymDeload.evaluate(input(days = days, races = listOf(LocalDate.of(2026, 12, 21) to "RACE_A")))
        assertEquals("the window starts Dec 14, more than a week away", GymDeload.Kind.NONE, far.kind)
    }

    @Test fun noCardWhenNoCompoundIsInTheWindow() {
        val d = LocalDate.of(2026, 12, 16)
        val iso = Gym.Session(d, Gym.Kind.ISO, light = true)
        val comp = Gym.Session(d.plusDays(1), Gym.Kind.COMPOUND, Gym.Lift.SQUAT, light = true)
        assertTrue(!GymDeload.worthSuggesting(listOf(iso)))
        assertTrue(GymDeload.worthSuggesting(listOf(iso, comp)))
        val lines = GymDeload.changeLines(listOf(comp, iso))
        assertEquals(2, lines.size)
        assertTrue(lines[0], lines[0].startsWith("Wed 16 isometrics"))
        assertTrue(lines[1], lines[1].contains("squat 2×3 at about 80 %"))
    }

    @Test fun keepPlanIsRememberedForTheWholeWeek() {
        assertEquals("lightweek|2026-12-14", GymDeload.weekKey(LocalDate.of(2026, 12, 16)))
        assertEquals(GymDeload.weekKey(LocalDate.of(2026, 12, 14)), GymDeload.weekKey(LocalDate.of(2026, 12, 20)))
    }
}
