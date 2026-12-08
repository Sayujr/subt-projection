package dev.subt.trainingwidget

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.subt.trainingwidget.MileageBuild.BaseWeek
import dev.subt.trainingwidget.MileageBuild.DayPlan
import dev.subt.trainingwidget.MileageBuild.GrowBy
import dev.subt.trainingwidget.MileageBuild.Seg
import dev.subt.trainingwidget.MileageBuild.Setup
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import kotlin.math.exp

/** The Build page's logic with synthetic data: steps, ramps, estimates, distribution, the push payload, review and undo. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MileageBuildTest {
    private val mon = LocalDate.of(2026, 12, 14)
    private val today = LocalDate.of(2026, 12, 7)

    @After fun tearDown() { BuildPending.hidden = emptySet() }

    private fun s(dow: Int, name: String, min: Int, desc: String = "", load: Double = 0.0, dist: Double? = null, id: Long? = null, reps: Int = 0, repMin: Int = 0, start: LocalDate = mon): MileageBuild.Session {
        val date = start.plusDays(dow.toLong())
        return MileageBuild.Session(id ?: (1000L + dow), date, name, "Run", MileageBuild.classify(name, min), min, load, dist, desc, null, "${date}T07:00:00", reps, repMin)
    }

    private val easyRate = MileageBuild.Rate(2.8, 0.75)
    private val est = MileageBuild.Estimates(easyRate, MileageBuild.Rate(3.0, 0.9), MileageBuild.Rate(2.8, 0.8), mapOf(3 to MileageBuild.Rate(4.4, 2.2)), emptyMap())

    private fun week(): BaseWeek = BaseWeek(mon, listOf(
        s(0, "Easy", 60), s(1, "3'x10 repeats", 75, reps = 10, repMin = 3), s(2, "E-Steady", 90), s(3, "Easy", 60), null, s(5, "Easy", 60), s(6, "Long run", 140),
    ))

    // ------------------------------------------------------------------ formatting, km

    @Test fun milesShowKilometresInBrackets() {
        assertEquals("60 mi (97 km)", MileageBuild.miKm(60.0))
        assertEquals("53.5 mi (86 km)", MileageBuild.miKm(53.5))
        assertEquals("56 mi (90 km)", MileageBuild.miKm(56.0))
        assertEquals("64.2 mi (103 km)", MileageBuild.miKm(64.2))
    }

    @Test fun timeFormat() {
        assertEquals("1h40", MileageBuild.timeText(100))
        assertEquals("45m", MileageBuild.timeText(45))
        assertEquals("10h04", MileageBuild.timeText(604))
        assertEquals("1h00", MileageBuild.timeText(60))
    }

    // ------------------------------------------------------------------ steps

    @Test fun percentStepsAreOnTheWeekNow() {
        val st = MileageBuild.steps(50.0, Setup(GrowBy.PCT, targetPct = 20.0, stepPct = 5.0, holdWeeks = 4, lighter = true), mon)
        assertEquals(listOf("Now", "+5%", "+10%", "+15%", "+20%"), st.map { it.label })
        assertEquals(listOf(50.0, 52.5, 55.0, 57.5, 60.0), st.map { it.miles })
        assertEquals(listOf(0, 1, 6, 11, 16), st.map { it.startWeek })
        assertEquals(mon.plusWeeks(6), st[2].start)
    }

    @Test fun customPercentEndsOnTheTarget() {
        val st = MileageBuild.steps(50.0, Setup(GrowBy.PCT, targetPct = 18.0, stepPct = 5.0), mon)
        assertEquals(5, st.size)
        assertEquals("+18%", st.last().label)
        assertEquals(59.0, st.last().miles, 1e-9)
        assertEquals(59.0, MileageBuild.targetOf(50.0, Setup(GrowBy.PCT, targetPct = 18.0)), 1e-9)
    }

    @Test fun mileStepsEndOnTheTargetMiles() {
        val st = MileageBuild.steps(50.0, Setup(GrowBy.MILES, targetMiles = 60.0, stepMiles = 3.0), mon)
        assertEquals(listOf(50.0, 53.0, 56.0, 59.0, 60.0), st.map { it.miles })
        assertEquals(listOf("Now", "+3 mi", "+6 mi", "+9 mi", "+10 mi"), st.map { it.label })
        assertEquals(10.0, MileageBuild.stepPctOf(50.0, Setup(GrowBy.MILES, stepMiles = 5.0)), 1e-9)
        assertEquals(5.0, MileageBuild.stepPctOf(50.0, Setup(GrowBy.PCT, stepPct = 5.0)), 1e-9)
    }

    @Test fun targetBelowTheWeekNowGivesNoSteps() {
        assertEquals(1, MileageBuild.steps(50.0, Setup(GrowBy.MILES, targetMiles = 48.0), mon).size)
    }

    @Test fun lighterWeekRunsAtThePreviousStepsLevel() {
        val setup = Setup(GrowBy.PCT, targetPct = 20.0, stepPct = 5.0, holdWeeks = 2, lighter = true)
        val st = MileageBuild.steps(50.0, setup, mon)
        val tl = MileageBuild.timeline(st, setup)
        assertEquals(12, tl.size)
        assertEquals(MileageBuild.WeekKind.NOW, tl[0].kind)
        assertEquals(listOf(52.5, 52.5), tl.subList(1, 3).map { it.miles })
        assertEquals(MileageBuild.WeekKind.LIGHTER, tl[3].kind); assertEquals(50.0, tl[3].miles, 1e-9)   // before +10%: back to Now
        assertEquals(55.0, tl[4].miles, 1e-9)
        assertEquals(MileageBuild.WeekKind.LIGHTER, tl[6].kind); assertEquals(52.5, tl[6].miles, 1e-9)   // before +15%: the +5% level
        assertEquals(MileageBuild.WeekKind.LIGHTER, tl[9].kind); assertEquals(55.0, tl[9].miles, 1e-9)
        assertEquals(60.0, tl.last().miles, 1e-9)
        val none = MileageBuild.timeline(MileageBuild.steps(50.0, setup.copy(lighter = false), mon), setup.copy(lighter = false))
        assertEquals(9, none.size)
        assertTrue(none.none { it.kind == MileageBuild.WeekKind.LIGHTER })
    }

    // ------------------------------------------------------------------ classes and estimates

    @Test fun classesFollowTheName() {
        assertEquals(Seg.SUBT, MileageBuild.classify("3'x10 repeats", 75))
        assertEquals(Seg.SUBT, MileageBuild.classify("10'x3 repeats", 80))
        assertEquals(Seg.ESTEADY, MileageBuild.classify("E-Steady 90", 90))
        assertEquals(Seg.ESTEADY, MileageBuild.classify("Alternating", 80))
        assertEquals(Seg.LONG, MileageBuild.classify("Long run", 140))
        assertEquals(Seg.EASY, MileageBuild.classify("Easy 60", 60))
    }

    @Test fun estimatesComeFromTheAthletesOwnRuns() {
        val easy = (1..3).map { MileageBuild.HistRun("e$it", "2026-11-0$it", "Easy 60", "Run", 3600, 10000.0, 45.0) }
        val laps = List(10) { MileageBuild.Lap(180.0, 800.0) }
        val subt = MileageBuild.HistRun("s1", "2026-11-10", "3'x10 repeats", "Run", 3600, 11000.0, 90.0, laps)
        val noLaps = MileageBuild.HistRun("s2", "2026-11-12", "6'x5 repeats", "Run", 3600, 10800.0, 80.0, null)
        val lng = MileageBuild.HistRun("l1", "2026-11-14", "Long run", "Run", 7200, 20000.0, 140.0)
        val steady = MileageBuild.HistRun("t1", "2026-11-16", "E-Steady", "Run", 3600, 11000.0, 60.0)
        val bike = MileageBuild.HistRun("b1", "2026-11-17", "Ride", "Ride", 3600, 30000.0, 50.0)
        val e = MileageBuild.estimate(easy + subt + noLaps + lng + steady + bike)
        assertEquals(10000.0 / 3600, e.easy.speed, 1e-6)
        assertEquals(0.75, e.easy.lpm, 1e-6)
        assertEquals(20000.0 / 7200, e.long.speed, 1e-6)
        assertEquals(140.0 / 120, e.long.lpm, 1e-6)
        assertEquals(11000.0 / 3600, e.steady.speed, 1e-6)
        // 3' reps: pace from the work laps (8000 m in 1800 s), load = (90 - 0.75 x 30 non-rep minutes) / 30 rep minutes
        assertEquals(8000.0 / 1800, e.reps.getValue(3).speed, 1e-6)
        assertEquals((90 - 0.75 * 30) / 30.0, e.reps.getValue(3).lpm, 1e-6)
        // 6' reps without laps: whole-session average speed over the 5 x 6' of the name
        assertEquals(10800.0 / 3600, e.reps.getValue(6).speed, 1e-6)
        assertEquals((80 - 0.75 * 30) / 30.0, e.reps.getValue(6).lpm, 1e-6)
        assertEquals(e.reps.getValue(6), e.repRate(10))   // nearest known rep length
        assertEquals(3, e.counts["easy"])
        assertEquals(2, e.counts["subt"])
    }

    @Test fun noHistoryFallsBackToDefaults() {
        val e = MileageBuild.estimate(emptyList())
        assertEquals(2.7, e.easy.speed, 1e-9)
        assertEquals(0.75, e.easy.lpm, 1e-9)
        assertTrue(e.repRate(3).speed > e.easy.speed)
    }

    // ------------------------------------------------------------------ distribution

    @Test fun addedTimeFillsEasyDaysFirstShortestFirst() {
        val w = week()
        val d = MileageBuild.distribute(w.days, 40, 140)
        assertEquals(40, d.add.sum()); assertEquals(0, d.unplaced)
        assertEquals(listOf(15, 0, 0, 15, 0, 10, 0), d.add.toList())
        // the three easy days (Mon, Thu, Sat) share it; nothing anywhere else
        assertEquals(0, d.add[1]); assertEquals(0, d.add[2]); assertEquals(0, d.add[4]); assertEquals(0, d.add[6])
        assertEquals(40, d.add[0] + d.add[3] + d.add[5])
        assertTrue(listOf(d.add[0], d.add[3], d.add[5]).all { it in 10..15 })
    }

    @Test fun thenTheSteadyDayThenSubtCoolDownAndNeverTheLongRun() {
        val w = week()
        val a = MileageBuild.distribute(w.days, 100, 140)
        assertEquals(30, a.add[0]); assertEquals(30, a.add[3]); assertEquals(30, a.add[5])   // easy days to 90 m
        assertEquals(10, a.add[2]); assertEquals(0, a.add[1]); assertEquals(0, a.add[6])
        val b = MileageBuild.distribute(w.days, 400, 140)
        assertEquals(20, b.add[2])                       // E-Steady to 110 m
        assertEquals(20, b.add[1])                       // SubT: up to 20 m extra easy cool-down
        assertEquals(0, b.add[6])                        // the long run is never touched
        assertEquals(0, b.add[4])                        // a rest day never gets a run
        assertEquals(400 - (90 + 20 + 20), b.unplaced)
    }

    @Test fun noDayPassesTheCap() {
        val w = week()
        val d = MileageBuild.distribute(w.days, 400, 80)
        for (i in 0..6) { val base = w.days[i]?.minutes ?: 0; if (w.days[i]?.seg != Seg.LONG) assertTrue("day $i", base + d.add[i] <= maxOf(80, base)) }
        assertEquals(20, d.add[0]); assertEquals(0, d.add[2])   // the E-Steady day is 90 m already: over the 80 cap, so no more
        assertEquals(0, d.add[6])
    }

    @Test fun autoPlanAddsTheMilesAtTheEasyPace() {
        val w = week()
        val plan = MileageBuild.autoPlan(w, 50.0, 53.0, est, 140)
        val added = plan.sumOf { it.addMin }
        // 3 mi at 2.8 m/s = 29.9 min, to the nearest 5
        assertEquals(30, added)
        assertTrue(plan.all { it.reps == (it.base?.reps ?: 0) && it.repMin == (it.base?.repMin ?: 0) })   // reps are never part of distribution
    }

    // ------------------------------------------------------------------ SubT rep change

    @Test fun repChangeRecomputesMilesTimeAndLoadAtRepPace() {
        val w = week()
        val none = (0..6).map { DayPlan(it, w.days[it]) }
        val longer = none.map { if (it.dow == 1) it.copy(repMin = 4) else it }       // 10 x 3' -> 10 x 4'
        val d = longer[1]
        assertEquals(10, d.repDeltaMin); assertEquals(85, d.totalMin); assertTrue(d.changed)
        val m0 = MileageBuild.planMetrics(none, est); val m1 = MileageBuild.planMetrics(longer, est)
        assertEquals(10, m1.minutes - m0.minutes)
        assertEquals(10 * 60 * 4.4 / MileageBuild.M_PER_MI, m1.miles - m0.miles, 1e-6)
        assertEquals(10 * 2.2, m1.load - m0.load, 1e-6)
        val fewer = none.map { if (it.dow == 1) it.copy(reps = 8) else it }
        assertEquals(-6, fewer[1].repDeltaMin)
        assertTrue(MileageBuild.planMetrics(fewer, est).miles < m0.miles)
    }

    @Test fun repsAndPowerBandsComeThroughThePushUntouched() {
        val desc = "Warmup\n- 15m easy\n\n10x\n- 3m 285-295W\n- 1m easy\n\nCooldown\n- 10m easy"
        val orig = s(1, "3'x10 repeats", 75, desc, reps = 10, repMin = 3, start = mon.plusWeeks(1), id = 77)
        val base = week()
        val plan = (0..6).map { DayPlan(it, base.days[it]) }.map { if (it.dow == 1) it.copy(addMin = 5) else it }
        val ev = MileageBuild.buildPush(plan, listOf(orig), listOf(mon.plusWeeks(1))).single()
        assertEquals(desc.replace("- 10m easy", "- 15m easy").replace("Warmup\n- 15m easy", "Warmup\n- 15m easy"), ev.description)
        assertTrue(ev.description!!.contains("10x\n- 3m 285-295W\n- 1m easy"))
        assertEquals(80 * 60, ev.movingSec)
        // a tuned rep count and length: header and work step change, the band text stays
        val tuned = plan.map { if (it.dow == 1) it.copy(addMin = 0, reps = 8, repMin = 4) else it }
        val ev2 = MileageBuild.buildPush(tuned, listOf(orig), listOf(mon.plusWeeks(1))).single()
        assertTrue(ev2.description!!.contains("8x\n- 4m 285-295W\n- 1m easy"))
        assertTrue(ev2.description!!.contains("Cooldown\n- 10m easy"))
        assertEquals((75 + 8 * 4 - 10 * 3) * 60, ev2.movingSec)
    }

    // ------------------------------------------------------------------ push payload

    @Test fun addedMinutesGoIntoTheCoolDown() {
        val desc = "Warmup\n- 10m easy\n\nCooldown\n- 10m easy"
        val orig = s(0, "Easy", 60, desc, start = mon.plusWeeks(1), id = 55)
        val base = week()
        val plan = (0..6).map { DayPlan(it, base.days[it]) }.map { if (it.dow == 0) it.copy(addMin = 10) else it }
        val evs = MileageBuild.buildPush(plan, listOf(orig), listOf(mon.plusWeeks(1)))
        assertEquals(1, evs.size)
        val e = evs[0]
        assertEquals(55L, e.replaces); assertEquals("2026-12-21", e.date); assertEquals("2026-12-21T07:00:00", e.startLocal)
        assertEquals("Warmup\n- 10m easy\n\nCooldown\n- 20m easy", e.description)
        assertEquals(70 * 60, e.movingSec); assertEquals(10, e.addedMin)
        assertEquals("Mon 21 Dec · 1h00 Easy", e.origLabel); assertEquals("1h10 Easy", e.newLabel)
        assertEquals("Easy", e.name); assertEquals("Run", e.type)
    }

    @Test fun aSteadyBlockAtTheEndGetsANewCoolDownStepAndAnEasyDescriptionWithoutStepsIsKept() {
        val d1 = "Warmup\n- 15m easy\n\n- 75m steady 75%"
        assertEquals("$d1\n\nCooldown\n- 10m easy", MileageBuild.addEasyToDescription(d1, Seg.ESTEADY, 10))
        val d2 = "Warmup\n- 15m easy\n\n10x\n- 3m 285W\n- 1m easy"                       // ends inside a repeat block
        assertEquals("$d2\n\nCooldown\n- 5m easy", MileageBuild.addEasyToDescription(d2, Seg.SUBT, 5))
        assertEquals("Just run easy", MileageBuild.addEasyToDescription("Just run easy", Seg.EASY, 10))
        assertEquals("", MileageBuild.addEasyToDescription("", Seg.EASY, 10))
        assertEquals("- 1h easy", MileageBuild.addEasyToDescription("- 1h easy", Seg.EASY, 0))
        assertEquals("- 70m easy", MileageBuild.addEasyToDescription("- 1h easy", Seg.EASY, 10))
    }

    @Test fun structuredWorkoutsGetTheMinutesOnTheirLastEasyStep() {
        val doc = """{"duration":3600,"steps":[{"duration":3000,"text":"Steady"},{"duration":600,"cooldown":true,"text":"Cooldown"}]}"""
        val out = JSONObject(MileageBuild.addEasyToDoc(doc, 300))
        assertEquals(900, out.getJSONArray("steps").getJSONObject(1).getInt("duration"))
        assertEquals(3900, out.getInt("duration"))
        assertEquals(3000, out.getJSONArray("steps").getJSONObject(0).getInt("duration"))
        val rep = """{"duration":3600,"steps":[{"reps":5,"steps":[{"duration":180}]}]}"""
        assertEquals(rep, MileageBuild.addEasyToDoc(rep, 300))
    }

    @Test fun onlyChangedDaysGetEventsAndOnlyForWeeksThatHaveOriginals() {
        val base = week()
        val plan = (0..6).map { DayPlan(it, base.days[it]) }.map { if (it.dow == 0 || it.dow == 3) it.copy(addMin = 10) else it }
        val w1 = mon.plusWeeks(1); val w2 = mon.plusWeeks(2); val w3 = mon.plusWeeks(3)
        fun wk(start: LocalDate, idBase: Long) = listOf(s(0, "Easy", 60, "- 60m easy", start = start, id = idBase), s(3, "Easy", 60, "- 60m easy", start = start, id = idBase + 3),
            s(5, "Easy", 60, start = start, id = idBase + 5))
        val originals = wk(w1, 100) + wk(w2, 200)
        val evs = MileageBuild.buildPush(plan, originals, listOf(w1, w2, w3))
        assertEquals(listOf(100L, 103L, 200L, 203L), evs.map { it.replaces })          // Mon + Thu of two weeks; the third has none; Sat unchanged
        assertTrue(evs.all { it.description == "- 70m easy" })
    }

    @Test fun oneRunADayAndSameKindOfSession() {
        val base = week()
        val plan = (0..6).map { DayPlan(it, base.days[it]) }.map { if (it.dow == 0) it.copy(addMin = 10) else it }
        val w1 = mon.plusWeeks(1)
        val long = s(0, "Easy", 60, "- 60m easy", start = w1, id = 1)
        val short = s(0, "Shakeout", 30, "- 30m easy", start = w1, id = 2)
        assertEquals(listOf(1L), MileageBuild.buildPush(plan, listOf(short, long), listOf(w1)).map { it.replaces })   // the day's longest run only
        val other = s(0, "3'x10 repeats", 70, "10x\n- 3m 280W", start = w1, id = 3, reps = 10, repMin = 3)
        assertTrue(MileageBuild.buildPush(plan, listOf(other), listOf(w1)).isEmpty())                               // not the kind of day it was in the week now
    }

    @Test fun plannedRunsParseFromIcuEvents() {
        val o = JSONObject("""{"id":9,"category":"WORKOUT","type":"Run","name":"3'x10 repeats","start_date_local":"2026-12-16T07:00:00",
            "moving_time":4500,"icu_training_load":88,"description":"10x\n- 3m 285W\n- 1m easy"}""")
        val se = MileageBuild.parseSession(o)!!
        assertEquals(Seg.SUBT, se.seg); assertEquals(75, se.minutes); assertEquals(10, se.reps); assertEquals(3, se.repMin); assertEquals(9L, se.eventId)
        assertNull(MileageBuild.parseSession(JSONObject("""{"id":1,"category":"RACE_A","type":"Run","name":"x","start_date_local":"2026-12-16T07:00:00","moving_time":600}""")))
        assertNull(MileageBuild.parseSession(JSONObject("""{"id":1,"category":"WORKOUT","type":"Ride","name":"x","start_date_local":"2026-12-16T07:00:00","moving_time":600}""")))
    }

    // ------------------------------------------------------------------ the week now

    @Test fun nextNormalWeekSkipsRaceAndRecoveryWeeks() {
        fun wk(m: LocalDate, total: Int) = listOf(s(0, "Easy", total / 3, start = m, id = m.toEpochDay() * 10), s(2, "Easy", total / 3, start = m, id = m.toEpochDay() * 10 + 1), s(5, "Easy", total / 3, start = m, id = m.toEpochDay() * 10 + 2))
        val m1 = LocalDate.of(2026, 12, 14); val m2 = m1.plusWeeks(1); val m3 = m1.plusWeeks(2); val m4 = m1.plusWeeks(3)
        val all = wk(m1, 300) + wk(m2, 300) + wk(m3, 120) + wk(m4, 310)
        assertEquals(m1, MileageBuild.pickBaseWeek(all, emptyList(), today)!!.monday)
        assertEquals(m1, MileageBuild.pickBaseWeek(all, listOf(m2.plusDays(6)), today)!!.monday)       // a race in the 2nd week removes only that week
        assertEquals(m4, MileageBuild.pickBaseWeek(wk(m1, 120) + wk(m2, 150) + wk(m3, 120) + wk(m4, 310), emptyList(), today)!!.monday)   // lighter weeks skipped
        assertNull(MileageBuild.pickBaseWeek(emptyList(), emptyList(), today))
    }

    // ------------------------------------------------------------------ history: peak, biggest held step

    private fun weeks(v: List<Double>) = v.mapIndexed { i, m -> LocalDate.of(2026, 1, 5).plusWeeks(i.toLong()) to m }

    @Test fun biggestHeldStepIsTheLargestRiseOfThe4WeekAverageThatStuck() {
        val h = MileageBuild.biggestHeld(weeks(List(8) { 30.0 } + List(8) { 33.0 }))!!
        assertEquals(10.0, h.pct, 0.01); assertEquals(30.0, h.fromMi, 0.01); assertEquals(33.0, h.toMi, 0.01)
        val spike = List(9) { 30.0 } + listOf(60.0) + List(6) { 30.0 }
        assertNull(MileageBuild.biggestHeld(weeks(spike)))     // a one-week spike that did not hold
        assertNull(MileageBuild.biggestHeld(weeks(List(8) { 30.0 })))
    }

    @Test fun yearAverageAndPeakIgnoreTheCurrentWeekAndEmptyWeeks() {
        val w = weeks(listOf(40.0, 0.0, 50.0, 30.0))
        val st = MileageBuild.yearStats(w, LocalDate.of(2026, 1, 26))!!    // Mon 26 Jan is week 4 (current: left out)
        assertEquals(45.0, st.first, 1e-9); assertEquals(50.0, st.second, 1e-9)
    }

    @Test fun weeklyMilesSumRunsPerWeek() {
        val runs = listOf(
            MileageBuild.HistRun("1", "2026-12-07", "Easy", "Run", 3600, 16093.44, 40.0), MileageBuild.HistRun("2", "2026-12-13", "Easy", "TrailRun", 3600, 16093.44, 40.0),
            MileageBuild.HistRun("3", "2026-12-08", "Ride", "Ride", 3600, 50000.0, 40.0), MileageBuild.HistRun("4", "2026-12-14", "Easy", "Run", 3600, 8046.72, 40.0))
        val w = MileageBuild.weeklyMiles(runs, LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 14))
        assertEquals(listOf(20.0, 5.0), w.map { it.second })
    }

    // ------------------------------------------------------------------ the 28-day Fitness ramp (CTL 42 / ATL 7 on top of intervals.icu's line)

    private fun steady(load: Double = 50.0, end: Int = 80): Snapshot {
        val kc = 1 - exp(-1.0 / 42); val ka = 1 - exp(-1.0 / 7)
        val days = (60 downTo 0).map { Day(today.minusDays(it.toLong()).toString(), load, load) }
        var c = load; var a = load
        val proj = (1..end).map { i -> c += (load - c) * kc; a += (load - a) * ka; Day(today.plusDays(i.toLong()).toString(), c, a) }
        return Snapshot(0, today.toString(), days, emptyList(), emptyList(), 0, emptyList(), proj)
    }

    @Test fun gentleRampKeepsFitnessWithinTheSafeRise() {
        val w = week(); val base = MileageBuild.baseMetrics(w, est).miles
        val ch = MileageBuild.rampMax28(steady(), today, w, base, Setup(GrowBy.PCT, targetPct = 20.0, stepPct = 5.0, holdWeeks = 4))!!
        assertTrue("change $ch", ch > 0 && ch <= MileageBuild.SAFE_HIGH)
        val fast = MileageBuild.rampMax28(steady(), today, w, base, Setup(GrowBy.PCT, targetPct = 40.0, stepPct = 40.0, holdWeeks = 4))!!
        assertTrue("change $fast", fast > MileageBuild.SAFE_HIGH)
    }

    @Test fun fastestSafeRampFindsTheShortestHoldOrNone() {
        val w = week(); val base = MileageBuild.baseMetrics(w, est).miles
        val ok = MileageBuild.fastestSafe(steady(), today, w, base, Setup(GrowBy.PCT, targetPct = 20.0, stepPct = 5.0))!!
        assertNotNull(ok.holdWeeks); assertTrue(ok.holdWeeks!! in 1..3); assertNotNull(ok.reach)
        val none = MileageBuild.fastestSafe(steady(), today, w, base, Setup(GrowBy.PCT, targetPct = 40.0, stepPct = 20.0))!!
        assertNull(none.holdWeeks)
    }

    @Test fun adviceWarnsAboutRampsFasterThanSafeAndStepsBiggerThanHeld() {
        val w = week(); val base = MileageBuild.baseMetrics(w, est).miles
        val hist = weeks(List(8) { 30.0 } + List(8) { 33.0 })
        val calm = MileageBuild.advise(steady(), today, w, base, Setup(GrowBy.PCT, targetPct = 20.0, stepPct = 5.0, holdWeeks = 4), hist)
        assertTrue(calm.warnings.joinToString(), calm.warnings.isEmpty())
        assertTrue(calm.summary.startsWith("4 steps of +5%, 4 weeks each"))
        assertNotNull(calm.fastest); assertTrue(calm.biggest!!.contains("+10%"))
        val brisk = MileageBuild.advise(steady(), today, w, base, Setup(GrowBy.PCT, targetPct = 40.0, stepPct = 20.0, holdWeeks = 4), hist)
        assertTrue(brisk.warnings.any { it.startsWith("Faster than the fastest safe ramp") })
        assertTrue(brisk.warnings.any { it.contains("bigger than the biggest you've held") })
        val noLight = MileageBuild.advise(steady(), today, w, base, Setup(GrowBy.PCT, targetPct = 20.0, stepPct = 5.0, holdWeeks = 4, lighter = false), weeks(List(16) { 20.0 }))
        assertTrue(noLight.warnings.any { it.contains("above your peak week") && it.contains("no lighter weeks") })
        val withLight = MileageBuild.advise(steady(), today, w, base, Setup(GrowBy.PCT, targetPct = 20.0, stepPct = 5.0, holdWeeks = 4, lighter = true), weeks(List(16) { 20.0 }))
        assertFalse(withLight.warnings.any { it.contains("above your peak week") })
    }

    @Test fun stepSimulationShowsFitnessAndFormZone() {
        val w = week()
        val extra = DoubleArray(7) { 6.0 }       // +6 load a day on top of the plan for 6 weeks
        val r = MileageBuild.simulateStep(steady(), today, w, mon.plusWeeks(1), extra)
        assertTrue(r.fitnessVsPlan!! > 2.0)
        assertNotNull(r.zone)
        assertTrue(r.formAvg!! < 0)   // more load than the plan: Fatigue runs ahead of Fitness
    }

    // ------------------------------------------------------------------ pending review, undo, Prefs

    private fun rec(reviewing: Boolean = true) = MileageBuild.PushRecord("+5%", 123L, listOf(
        MileageBuild.Pushed(901, 101, "2026-12-21", "Mon 21 Dec · 1h00 Easy", "1h10 Easy"),
        MileageBuild.Pushed(902, 103, "2026-12-24", "Thu 24 Dec · 1h00 Easy", "1h10 Easy"),
        MileageBuild.Pushed(903, 105, "2026-12-26", "Sat 26 Dec · 1h00 Easy", "1h10 Easy"),
    ), reviewing)

    @Test fun pendingReviewHidesOnlyTheReplacedOriginals() {
        val items = listOf(101L, 103L, 105L, 107L, null).map { Workout("Easy", "Run", 3600, 40, 10000.0, WorkoutStatus.PLANNED, "2026-12-21", eventId = it) }
        val hidden = MileageBuild.hiddenOriginals(rec())
        assertEquals(setOf(101L, 103L, 105L), hidden)
        assertEquals(listOf<Long?>(107L, null), MileageBuild.excludeReplaced(items, hidden).map { it.eventId })
        assertTrue(MileageBuild.hiddenOriginals(rec(reviewing = false)).isEmpty())
        assertTrue(MileageBuild.hiddenOriginals(null).isEmpty())
        assertEquals(5, MileageBuild.excludeReplaced(items, emptySet()).size)
    }

    @Test fun undoDeletesOnlyTheAppCreatedEvents() {
        val r = rec()
        assertEquals(listOf(901L, 902L, 903L), MileageBuild.undoIds(r))
        assertTrue(MileageBuild.undoIds(r).none { it in setOf(101L, 103L, 105L) })
    }

    @Test fun removeDeletesOnlyTickedOriginalsOfThisPush() {
        val r = rec()
        assertEquals(listOf(101L, 105L), MileageBuild.removableOriginals(r, setOf(101L, 105L, 999L)))
        assertTrue(MileageBuild.removableOriginals(r, emptySet()).isEmpty())
        assertEquals(3, MileageBuild.reviewRows(r).size)
        val twice = r.copy(items = r.items + MileageBuild.Pushed(904, 101, "2026-12-21", "x", "y"))
        assertEquals(3, MileageBuild.reviewRows(twice).size)                        // one row per original
    }

    @Test fun bannerAndButtonsReadLikeTheMockup() {
        assertEquals("3 new sessions added · 3 old ones still on intervals. Until you remove them, the plan counts both. Charts here count only the new ones.", MileageBuild.bannerText(rec()))
        assertEquals("Push +5% to intervals · adds 12 sessions", MileageBuild.pushLabel("+5%", 12))
    }

    @Test fun recordSurvivesJson() {
        val r = rec()
        assertEquals(r, MileageBuild.PushRecord.fromJson(r.toJson()))
        assertNull(MileageBuild.PushRecord.fromJson(null))
        assertNull(MileageBuild.PushRecord.fromJson("not json"))
    }

    @Test fun prefsKeepTheRecordAndTheAppsOwnPlanLeavesTheOriginalsOut() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val t = LocalDate.now()
        fun w(id: Long) = Workout("Easy", "Run", 3600, 40, 10000.0, WorkoutStatus.PLANNED, t.plusDays(1).toString(), eventId = id, startLocal = "${t.plusDays(1)}T07:00:00")
        Prefs.saveSnapshot(ctx, Snapshot(System.currentTimeMillis(), t.toString(), listOf(Day(t.toString(), 50.0, 50.0)), listOf(w(500)), week = listOf(w(101), w(102)), ahead = listOf(w(103))), 42)
        assertEquals(setOf(101L, 102L, 103L), Prefs.snapshot(ctx)!!.let { s -> (s.week + s.ahead).mapNotNull { it.eventId }.toSet() })
        Prefs.saveBuildPush(ctx, MileageBuild.PushRecord("+5%", 1L, listOf(
            MileageBuild.Pushed(901, 101, "d", "a", "b"), MileageBuild.Pushed(902, 103, "d", "a", "b"))))
        assertEquals(setOf(101L, 103L), BuildPending.hidden)
        val s = Prefs.snapshot(ctx)!!
        assertEquals(listOf<Long?>(102L), s.week.map { it.eventId }); assertTrue(s.ahead.isEmpty())
        assertEquals(setOf(901L, 902L), Prefs.buildPush(ctx)!!.items.map { it.newId }.toSet())
        // "Keep both" is still pending; deciding (record cleared) brings the originals back into the plan
        Prefs.saveBuildPush(ctx, null)
        assertTrue(BuildPending.hidden.isEmpty())
        assertEquals(2, Prefs.snapshot(ctx)!!.week.size)
    }

    @Test fun setupIsSavedBetweenVisits() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(Setup(), Prefs.buildSetup(ctx))
        val s = Setup(GrowBy.MILES, targetMiles = 62.5, stepMiles = 3.0, holdWeeks = 3, lighter = false, capMin = 150)
        Prefs.saveBuildSetup(ctx, s)
        assertEquals(s, Prefs.buildSetup(ctx))
    }
}
