package dev.subt.trainingwidget

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

/** The training rules the app shows you. A change that breaks one fails the build before it reaches the phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RulesTest {
    private lateinit var ctx: Context

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        Net.offline = true
        ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE).edit().clear().commit()
    }

    // ---- Form zones (intervals.icu bands)
    @Test fun formZones() {
        assertEquals(FormZone.HIGH_RISK, FormZone.of(-31.0))
        assertEquals(FormZone.OPTIMAL, FormZone.of(-30.0))
        assertEquals(FormZone.OPTIMAL, FormZone.of(-10.1))
        assertEquals(FormZone.GREY, FormZone.of(-10.0))
        assertEquals(FormZone.GREY, FormZone.of(4.9))
        assertEquals(FormZone.FRESH, FormZone.of(5.0))
        assertEquals(FormZone.TRANSITION, FormZone.of(25.0))
    }

    // ---- Week bars: the mark must agree with the bar and the dashed plan outline
    @Test fun planMarks() {
        val tol = 15
        assertNull("nothing planned → no mark", Charts.planMark(56, 0, tol))
        assertEquals("unplanned walk on a missed-bike day → more than planned", 1, Charts.planMark(11, 5, tol))
        assertEquals(0, Charts.planMark(100, 100, tol))
        assertEquals(0, Charts.planMark(115, 100, tol))
        assertEquals(1, Charts.planMark(116, 100, tol))
        assertEquals(0, Charts.planMark(85, 100, tol))
        assertEquals(2, Charts.planMark(84, 100, tol))
        assertEquals("missed whole day", 2, Charts.planMark(0, 34, tol))
        assertEquals("short of plan", 2, Charts.planMark(65, 87, tol))
    }

    // ---- Period trend arrows on the Today chart
    @Test fun periodTrend() {
        assertEquals(1, Charts.trend((0..27).map { 50.0 + it * 0.2 }, 1.0))     // +5.4 over 4 weeks → up
        assertEquals(-1, Charts.trend((0..27).map { 60.0 - it * 0.2 }, 1.0))
        assertEquals(0, Charts.trend((0..27).map { 55.0 + (it % 2) * 0.5 }, 1.0)) // noise only → flat
    }

    // ---- Daily load survives the app's cache
    @Test fun dayLoadRoundTrip() {
        val t = LocalDate.now().toString()
        val snap = Snapshot(1L, t, listOf(Day(t, 50.0, 45.0, load = 47.0)), emptyList(),
            races = listOf(Race(t, "Half", "Run", "RACE_A", distanceM = 21097.0, eventId = 104230892L)))
        val back = Snapshot.fromJson(snap.toJson())!!
        assertEquals(47.0, back.days.first().load!!, 1e-9)
        assertEquals(104230892L, back.races.first().eventId)
    }

    // ---- Notifications: time windows and the pre-race pause
    @Test fun notifyRules() {
        val t = java.time.LocalTime.of(4, 0)
        assertTrue(NotifySettings.inWindow(t, 4 * 60))
        assertFalse(NotifySettings.inWindow(java.time.LocalTime.of(3, 59), 4 * 60))
        assertFalse(NotifySettings.inWindow(java.time.LocalTime.of(10, 0), 4 * 60, 6))
        val today = LocalDate.of(2026, 11, 19)
        val race = Race("2026-11-21", "Half", "Run", "RACE_A")
        assertNotNull("2 days before pauses", NotifySettings.pausingRace(today, listOf(race)))
        assertNotNull("race day pauses", NotifySettings.pausingRace(today.plusDays(2), listOf(race)))
        assertNull("3 days before doesn't", NotifySettings.pausingRace(today.minusDays(1), listOf(race)))
        assertNull("day after doesn't", NotifySettings.pausingRace(today.plusDays(3), listOf(race)))
    }

    // ---- SubT from SubT workouts
    @Test fun subtWorkoutNames() {
        assertEquals(listOf(3.0), SubtWorkouts.repLengths("3'x10 repeats"))
        assertEquals(listOf(6.0), SubtWorkouts.repLengths("6'x5 repeats"))
        assertEquals(listOf(3.0, 10.0), SubtWorkouts.repLengths("3'x3 + 10'x3 repeats cpt"))
        assertEquals("12' cpt isn't a SubT rep", listOf(3.0), SubtWorkouts.repLengths("3'x3, 12' cpt repeats"))
        assertTrue(SubtWorkouts.isSubtWorkout("3' repeats & 5k TT 🎃"))
        assertTrue(SubtWorkouts.isSubtWorkout("Town A - NSM Flex Sub-Ts 160-165"))
        assertFalse(SubtWorkouts.isSubtWorkout("18 x 45/15 repeats"))
        assertFalse(SubtWorkouts.isSubtWorkout("400s, 800 repeats cpt"))
        assertFalse(SubtWorkouts.isSubtWorkout("1h easy"))
        assertEquals(SubtWorkouts.Kind.SHORT, SubtWorkouts.kind(180))
        assertEquals(SubtWorkouts.Kind.MEDIUM, SubtWorkouts.kind(360))
        assertEquals(SubtWorkouts.Kind.LONG, SubtWorkouts.kind(600))
        assertTrue(SubtWorkouts.matchesRep(185.0, listOf(3.0)))
        assertFalse("a 12-min CP effort isn't a 3' rep", SubtWorkouts.matchesRep(720.0, listOf(3.0)))
    }

    @Test fun subtAverageAndTestEfforts() {
        fun rep(i: Int, sec: Int, pace: Double, w: Double? = null) = SubtRep("a1", "2026-11-03", "3'x4 repeats", i, sec, pace, 160.0, 165.0, w)
        // A fast rep alone isn't dropped any more…
        assertEquals(4, SubtWorkouts.dropTestEfforts(listOf(rep(1, 180, 4.40), rep(2, 180, 4.36), rep(3, 180, 4.38), rep(4, 180, 3.95))).size)
        // …only one with power 50 W+ above its siblings
        val reps = listOf(rep(1, 180, 4.40, 315.0), rep(2, 180, 4.36, 318.0), rep(3, 180, 4.38, 320.0), rep(4, 180, 3.95, 372.0))
        val kept = SubtWorkouts.dropTestEfforts(reps)
        assertEquals(3, kept.size)
        assertEquals("49 W above stays", 4, SubtWorkouts.dropTestEfforts(reps.dropLast(1) + rep(4, 180, 4.0, 367.0)).size)
        // time-weighted average pace = total time / total distance
        val avg = SubtWorkouts.avgPace(listOf(rep(1, 600, 4.0), rep(2, 300, 5.0)))
        assertEquals(900.0 / (600 / 4.0 + 300 / 5.0), avg, 1e-9)
        val m = SubtWorkouts.months(kept)
        assertEquals(1, m.size); assertEquals(3, m[0].laps); assertFalse(m[0].outlier)
    }

    @Test fun subtRuleSwitch() {
        val page = SubtData(1L, listOf(
            SubtMonth("2026-03", 4.90, 8, false), SubtMonth("2026-04", 4.85, 9, false),
            SubtMonth("2026-05", 5.20, 7, false), SubtMonth("2026-06", 5.10, 6, false),
        ), 5, "2026-06-20")
        fun rep(d: String, p: Double) = SubtRep("x$d", d, "6'x5 repeats", 1, 360, p, 158.0, 164.0, null)
        val reps = listOf(rep("2026-05-05", 4.60), rep("2026-05-12", 4.62), rep("2026-05-19", 4.58), rep("2026-06-02", 4.55))
        val m = SubtWorkouts.merge(page, reps, LocalDate.of(2026, 6, 10))!!
        assertEquals(listOf("2026-03", "2026-04", "2026-05", "2026-06"), m.months.map { it.month })
        assertEquals("old rule kept before May", 4.85, m.months[1].pace, 1e-9)
        assertEquals("reps from May", SubtWorkouts.avgPace(reps.subList(0, 3)), m.months[2].pace, 1e-9)
        // once HR-rule laps for the early months are read, they replace the page data
        val withOld = SubtWorkouts.merge(page, reps + rep("2026-04-08", 4.70) + rep("2026-04-15", 4.74), LocalDate.of(2026, 6, 10))!!
        assertEquals(listOf("2026-04", "2026-05", "2026-06"), withOld.months.map { it.month })
        assertEquals(SubtWorkouts.avgPace(listOf(rep("a", 4.70), rep("b", 4.74))), withOld.months[0].pace, 1e-9)
        assertEquals("no reps yet → page data", page, SubtWorkouts.merge(page, emptyList()))
    }

    @Test fun subtMixAdjustedAndRolling() {
        fun rep(d: String, sec: Int, pace: Double) = SubtRep("a$d$sec", d, "x", 1, sec, pace, 160.0, 165.0, null)
        // Same fitness: short reps always 4:20, long reps always 4:40. Month A mostly long, month B mostly short.
        val a = List(6) { rep("2026-06-0${it + 1}", 600, 4 + 40 / 60.0) } + List(2) { rep("2026-06-1${it}", 180, 4 + 20 / 60.0) }
        val b = List(2) { rep("2026-07-0${it + 1}", 600, 4 + 40 / 60.0) } + List(6) { rep("2026-07-1${it}", 180, 4 + 20 / 60.0) }
        val raw = SubtWorkouts.months(a + b)
        assertTrue("raw average is fooled by the mix", raw[1].pace < raw[0].pace - 3 / 60.0)
        val adj = SubtWorkouts.toSubtData(a + b, LocalDate.of(2026, 7, 20)).months
        assertEquals("mix-adjusted months match", adj[0].pace, adj[1].pace, 0.5 / 60)
        // rolling 28 days needs 3+ reps
        assertNotNull(SubtWorkouts.current(a + b, LocalDate.of(2026, 7, 20)))
        assertNull(SubtWorkouts.current(a + b, LocalDate.of(2026, 9, 30)))
    }

    @Test fun trendError() {
        val steady = (0..5).map { SubtMonth("2026-0${it + 5}", 4.6 - it * 2 / 60.0, 6, false) }
        val (sl, se) = SubtWorkouts.trendWithError(steady)!!
        assertEquals(-2.0, sl * 60, 0.01); assertEquals(0.0, se * 60, 0.01)
        assertEquals("˄ 3s/mi faster", SubtWorkouts.trendText(sl to se))
        val noisy = listOf(4.60, 4.50, 4.62, 4.52, 4.61, 4.53).mapIndexed { i, p -> SubtMonth("2026-0${i + 5}", p, 6, false) }
        val (sl2, se2) = SubtWorkouts.trendWithError(noisy)!!
        assertTrue("noise: error bigger than the slope", se2 > kotlin.math.abs(sl2))
    }

    @Test fun subtLapRules() {
        // HR rule (before May): any lap, avg HR 155–172, 2–12 min, not slower than 5:45
        assertTrue(SubtWorkouts.oldRuleLap(160.0, 300.0, 4.6))
        assertTrue(SubtWorkouts.oldRuleLap(155.0, 120.0, 5.75))
        assertFalse("HR too low", SubtWorkouts.oldRuleLap(150.0, 300.0, 4.6))
        assertFalse("HR too high", SubtWorkouts.oldRuleLap(175.0, 300.0, 4.6))
        assertFalse("too short", SubtWorkouts.oldRuleLap(160.0, 100.0, 4.6))
        assertFalse("too long", SubtWorkouts.oldRuleLap(160.0, 800.0, 4.6))
        assertFalse("slower than 5:45", SubtWorkouts.oldRuleLap(160.0, 300.0, 5.9))
        assertFalse("no HR", SubtWorkouts.oldRuleLap(null, 300.0, 4.6))
        // 3-6-10 rule (from May)
        assertTrue(SubtWorkouts.newRuleRep(360.0, 4.5, listOf(6.0)))
        assertFalse("slower than 5:45", SubtWorkouts.newRuleRep(360.0, 6.0, listOf(6.0)))
        assertFalse("wrong length", SubtWorkouts.newRuleRep(600.0, 4.5, listOf(6.0)))
    }

    // ---- Workout detail: steps against targets
    @Test fun workoutDetailSteps() {
        val det = WorkoutDetail.fromRaw(Fixture.workoutRaw(), null)
        assertEquals(350.0, det.ftp!!, 1e-9)                       // CP of that day, from the activity
        assertEquals(9, det.steps.size)
        val kinds = det.steps.map { it.kind }
        assertEquals(WorkoutDetail.Kind.WARMUP, kinds.first()); assertEquals(WorkoutDetail.Kind.COOLDOWN, kinds.last())
        assertEquals(4, det.steps.count { it.isWork })
        assertEquals(3, kinds.count { it == WorkoutDetail.Kind.RECOVERY })
        val w1 = det.steps.first { it.isWork }
        assertEquals(315.0, w1.loW!!, 1e-6); assertEquals(332.5, w1.hiW!!, 1e-6)   // 90–95 % of 350
        assertEquals(0, w1.vsTarget)
        assertTrue(w1.inTarget!! in 0.5..1.0)
        assertTrue(w1.hr165!! >= w1.hr172!! - 1e-9 || w1.hr172 >= w1.hr165)
        assertEquals(1, det.steps.last { it.isWork }.vsTarget)     // 336 W: over the 332.5 top
        // Summary covers work steps only
        val wk = det.work!!
        assertEquals(4, wk.count); assertEquals(4 * 360, wk.seconds)
        assertTrue("work average excludes warm-up and recoveries", wk.power.avg!! > 315)
        assertTrue(wk.power.min!! < wk.power.avg && wk.power.max!! > wk.power.avg)
        assertNotNull(wk.inTarget); assertNotNull(wk.hr172)
    }

    @Test fun workoutPlanAlignment() {
        fun step(lo: Int, hi: Int, dur: Int) = org.json.JSONObject().put("duration", dur).put("power", org.json.JSONObject().put("start", lo).put("end", hi).put("units", "%ftp"))
        // Easy day: every step is easy, so they all count as work
        val easy = org.json.JSONObject().put("steps", org.json.JSONArray().put(step(60, 70, 1800)).put(step(62, 72, 1800)))
        assertTrue(WorkoutDetail.flattenPlan(easy, 350.0).all { it.kind == WorkoutDetail.Kind.WORK })
        // No FTP → no watt targets
        assertTrue(WorkoutDetail.flattenPlan(easy, null).all { it.loW == null })
        // An extra unplanned interval (e.g. a stop) doesn't shift the targets of later steps
        val plan = WorkoutDetail.flattenPlan(Fixture.workoutRaw().getJSONObject("e").getJSONObject("workout_doc"), 350.0)
        assertEquals(10, plan.size)   // warm-up, 4 × (work + recovery), cool-down
        val lengths = listOf(600.0, 360.0, 30.0, 120.0, 360.0, 120.0, 360.0, 120.0, 360.0, 480.0).map { it to 0.0 }
        val m = WorkoutDetail.align(plan, lengths)
        assertNull(m[2]); assertEquals(WorkoutDetail.Kind.RECOVERY, m[3]!!.kind); assertEquals(WorkoutDetail.Kind.COOLDOWN, m[9]!!.kind)
    }

    @Test fun workoutPlanRealShapes() {
        fun pw(lo: Int, hi: Int, dur: Int) = org.json.JSONObject().put("duration", dur).put("power", org.json.JSONObject().put("start", lo).put("end", hi).put("units", "%ftp"))
        fun grp(n: Int, vararg st: org.json.JSONObject) = org.json.JSONObject().put("reps", n).put("steps", org.json.JSONArray().apply { st.forEach { put(it) } })
        // Strides + a 3' time trial + 10' SubT reps in one session: the SubT reps must still be work
        val mixed = org.json.JSONObject().put("steps", org.json.JSONArray()
            .put(pw(55, 70, 900).put("warmup", true))
            .put(grp(2, pw(115, 125, 30), pw(20, 60, 60)))
            .put(pw(120, 150, 20)).put(pw(112, 120, 180)).put(pw(44, 70, 300))
            .put(grp(3, pw(88, 91, 600), pw(40, 60, 120)))
            .put(pw(55, 70, 900).put("cooldown", true)))
        val plan = WorkoutDetail.flattenPlan(mixed, 351.0)
        val tens = plan.filter { it.seconds == 600 }
        assertEquals(3, tens.size); assertTrue("10' reps are work", tens.all { it.kind == WorkoutDetail.Kind.WORK })
        assertTrue("strides aren't work", plan.filter { it.seconds in 1..39 }.none { it.kind == WorkoutDetail.Kind.WORK })
        assertEquals(WorkoutDetail.Kind.RECOVERY, plan.first { it.seconds == 300 }.kind)
        // The 3' at 112–120 % is a test effort and doesn't set the bar for the work rule
        assertEquals(WorkoutDetail.Kind.TEST, plan.first { it.seconds == 180 }.kind)
        // Bike session with HR-only targets (75–85 % of max HR 194 = 145.5–164.9 bpm)
        fun hr(lo: Int, hi: Int, dur: Int) = org.json.JSONObject().put("duration", dur).put("hr", org.json.JSONObject().put("start", lo).put("end", hi).put("units", "%hr"))
        val bike = org.json.JSONObject().put("steps", org.json.JSONArray().put(hr(50, 65, 600).put("warmup", true)).put(grp(5, hr(75, 85, 360), hr(50, 60, 60))).put(hr(50, 65, 600).put("cooldown", true)))
        val bp = WorkoutDetail.flattenPlan(bike, 351.0, 194.0, 172.0)
        val work = bp.filter { it.kind == WorkoutDetail.Kind.WORK }
        assertEquals(5, work.size); assertTrue(work.all { it.hrTarget })
        assertEquals(145.5, work[0].loW!!, 0.01); assertEquals(164.9, work[0].hiW!!, 0.01)
    }

    @Test fun subtKindSeriesCleaned() {
        fun rep(d: String, sec: Int, pace: Double) = SubtRep("a$d$sec$pace", d, "x", 1, sec, pace, 160.0, 165.0, null)
        val june = List(3) { rep("2026-06-0${it + 1}", 180, 4.75) } + List(3) { rep("2026-06-1$it", 600, 5.0) }
        // July: long reps "faster" than short ones (weird data), and only 2 medium reps
        val july = List(3) { rep("2026-07-0${it + 1}", 180, 4.75) } + List(3) { rep("2026-07-1$it", 600, 4.62) } + List(2) { rep("2026-07-2$it", 360, 4.9) }
        val s = SubtWorkouts.kindSeries(june + july).toMap()
        assertEquals(listOf("2026-06"), s[SubtWorkouts.Kind.LONG]!!.map { it.month })
        assertEquals(listOf("2026-06", "2026-07"), s[SubtWorkouts.Kind.SHORT]!!.map { it.month })
        assertNull("2 reps isn't enough for a point", s[SubtWorkouts.Kind.MEDIUM])
    }

    @Test fun workStepIgnoresRamp() {
        // Fixture reps start ~40 W low for 12 s: the step minimum must not show that ramp
        val det = WorkoutDetail.fromRaw(Fixture.workoutRaw(), null)
        val w1 = det.steps.first { it.isWork }
        assertTrue("min ${w1.power.min} reflects the rep, not the ramp", w1.power.min!! > 300)
        assertEquals(5, WorkoutDetail.RAMP)
        assertEquals(5, WorkoutDetail.afterRamp(0, 359)); assertEquals(5, WorkoutDetail.afterRamp(0, 19)); assertEquals(3, WorkoutDetail.afterRamp(0, 11))
        val sm = WorkoutDetail.smooth(listOf(0.0, 10.0, 20.0, null, 40.0), 2)
        assertEquals(15.0, sm[2]!!, 1e-9); assertNull(sm[3])
    }

    // ---- TT / race / CP test detection by name
    @Test fun ttNames() {
        listOf("5K TT", "Time trial 3K", "Parkrun", "CP test", "CPT 9min", "Race", "Spring race").forEach {
            assertTrue("should count as TT/race: $it", Streaks.isTtName(it))
        }
        listOf("Race pace intervals", "race-pace 2x5k", "Easy run", "Attack the hills", "Recovery", "CPU").forEach {
            assertFalse("should not count: $it", Streaks.isTtName(it))
        }
    }

    // ---- Taper formula
    @Test fun taperReference() {
        assertEquals(0.5 * 60 + 0.3 * 58 + 0.2 * 55, Taper.reference(60.0, 58.0, 55.0)!!, 1e-9)
        assertEquals("missing peaks re-weight", 60.0, Taper.reference(60.0, null, null)!!, 1e-9)
        assertNull(Taper.reference(null, null, null))
    }

    @Test fun taperTargetsMarathonA() {
        val race = LocalDate.of(2027, 4, 20)
        val series = (0..150).map { Day(race.minusDays(it.toLong()).toString(), 60.0, 55.0) }
        val t = Taper.targets(series, race, "RACE_A", RaceDistance.FULL, emptyList(), 1)!!
        assertEquals(60.0, t.ref, 1e-9)
        assertEquals(0.61, t.f, 1e-9)                      // A 0.66, marathon −0.05
        assertEquals((0.61 - 0.03) * 60, t.fatTarget, 1e-9) // aim at the low end
        assertTrue(t.fatLo < t.fatTarget && t.fatTarget < t.fatHi)
        assertEquals(0.91 * 60, t.floor, 1e-9)              // 0.92 − 0.01 for an A race
    }

    @Test fun taperBlendsImprovedRaces() {
        val race = LocalDate.of(2027, 4, 20)
        val series = (0..150).map { Day(race.minusDays(it.toLong()).toString(), 60.0, 55.0) }
        val hist = listOf(
            RaceResult("2025-10-01", "Half", "RACE_B", 21097.0, 5900.0, null, 50.0, 30.0, 50.0, 50.0, 50.0),
            RaceResult("2026-03-01", "Half", "RACE_B", 21097.0, 5700.0, null, 50.0, 35.0, 50.0, 50.0, 50.0),
        )
        assertEquals(1, Taper.improvedRaces(hist).size)
        val t = Taper.targets(series, race, "RACE_A", RaceDistance.FULL, hist, 1)!!
        assertEquals(0.5 * 0.61 + 0.5 * 0.70, t.f, 1e-9)
    }

    // ---- SubT model: projections never slower than a PB, never faster than the floor
    @Test fun predictionsNeverSlowerThanPb() {
        SubtModel.GAP = 0.20; SubtModel.PB5K = 20 * 60 + 40.0
        for (p in listOf(4.2, 4.5, 4.8, 5.2)) assertTrue(SubtModel.fiveK(p) <= SubtModel.PB5K!! + 1e-9)
        SubtModel.PB5K = null; SubtModel.GAP = SubtModel.PAGE_GAP
    }

    @Test fun subtPathImprovesAndRespectsFloor() {
        val path = SubtModel.path(4.6, SubtModel.FAST, 60)
        assertTrue(path.zipWithNext().all { (a, b) -> b <= a })
        assertTrue(path.all { it >= SubtModel.FLOOR })
    }

    // ---- Verdict
    private fun snapWith(rhrToday: Double, formToday: Double, today: List<Workout> = listOf(Workout("3x10' SubT", "Run", 4200, 65, 0.0, WorkoutStatus.PLANNED)), week: List<Workout> = emptyList()): Snapshot {
        val t = LocalDate.now()
        // Today's call reads yesterday's end of day: yesterday carries [formToday], today's own row (nothing done yet) shows +4
        val days = (40 downTo 2).map { Day(t.minusDays(it.toLong()).toString(), 55.0, 57.0, rhr = 50.0 + (it % 3) * 0.5) } +
            Day(t.minusDays(1).toString(), 55.0, 55.0 - formToday, rhr = 50.0) +
            Day(t.toString(), 55.0, 51.0, rhr = rhrToday)
        return Snapshot(System.currentTimeMillis(), t.toString(), days, today, week = week)
    }

    @Test fun verdictFollowsPlan() {
        val t = LocalDate.now()
        val easy = listOf(Workout("50m Easy", "Run", 3000, 40, 0.0, WorkoutStatus.PLANNED, date = t.toString()))
        val yHard = listOf(Workout("6'x4 repeats SubT", "Run", 3400, 66, 0.0, WorkoutStatus.DONE, date = t.minusDays(1).toString()))
        val v = Verdict.compute(snapWith(50.5, -2.0, easy, yHard))!!
        assertEquals(Verdict.Call.BUILD, v.call)
        assertTrue(v.headline, v.headline.contains("build the volume"))
        assertTrue(v.reasons.first().second.contains("absorbed"))
        val long = listOf(Workout("Long run 26 km", "Run", 7800, 120, 0.0, WorkoutStatus.PLANNED, date = t.toString()))
        assertTrue(Verdict.compute(snapWith(50.5, -2.0, long))!!.headline.contains("long run"))
        assertEquals(Verdict.Call.RECOVER, Verdict.compute(snapWith(50.5, -2.0, emptyList()))!!.call)
        // Hold on an easy day says keep it easy, not "keep intensity controlled"
        assertEquals("Easy day fits: keep HR under 124", Verdict.compute(snapWith(58.0, -2.0, easy))!!.headline)
        assertEquals("Long run fits: keep HR under 145", Verdict.compute(snapWith(58.0, -2.0, long))!!.headline)
    }

    @Test fun verdictCalls() {
        assertEquals(Verdict.Call.PUSH, Verdict.compute(snapWith(50.5, -2.0))!!.call)
        assertEquals(Verdict.Call.HOLD, Verdict.compute(snapWith(58.0, -2.0))!!.call)          // RHR spike
        assertEquals(Verdict.Call.BACK_OFF, Verdict.compute(snapWith(58.0, -32.0))!!.call)     // spike + High risk zone (Form below -30)
        // Your entered RHR wins over intervals.icu
        assertEquals(Verdict.Call.PUSH, Verdict.compute(snapWith(58.0, -2.0), rhrToday = 50.5)!!.call)
    }

    @Test fun todaysCallUsesYesterdaysFetchedForm() {
        val t = LocalDate.now()
        val y = t.minusDays(1)
        FormCalc.percent = true
        try {
            val days = (40 downTo 2).map { Day(t.minusDays(it.toLong()).toString(), 57.0, 58.0, rhr = 50.0) } +
                Day(y.toString(), 57.068, 57.680, rhr = 50.0, icuFit = 57.068, icuFat = 57.680, icuForm = -0.612) +
                Day(t.toString(), 57.5, 55.0, rhr = 50.0)
            Prefs.saveSnapshot(ctx, Snapshot(System.currentTimeMillis(), t.toString(), days, emptyList(), formPercent = true), days.size)
            val back = Prefs.snapshot(ctx)!!
            assertEquals("the fetched Form comes back with the snapshot", -0.612, back.days.first { it.date == y.toString() }.icuForm!!, 1e-9)
            val dow = y.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)
            val v = Verdict.compute(back)!!
            // (57 - 58) / 57 = -1.75 % shown as -2 %, with the weekday of the day it is read from, not today's +4 %
            assertTrue(v.reasons.toString(), v.reasons.any { it.second.startsWith("Form −2% ($dow)") })
            assertTrue(Verdict.explain(back).any { it.first == "Form ($dow)" && it.second.startsWith("−2%") })
            assertEquals("points mode shows intervals.icu's own figure", -0.612, FormCalc.shown(57.068, 57.680, -0.612, pct = false), 1e-9)
        } finally { FormCalc.percent = false }
    }

    @Test fun todaysPlanIntoHighRiskIsOnlyAFlag() {
        val big = listOf(Workout("3x10' SubT", "Run", 7200, 600, 0.0, WorkoutStatus.PLANNED))
        // intervals.icu's row for today already counts today's planned load
        val base = snapWith(50.5, -2.0, big)
        val kc = 1 - Math.exp(-1.0 / 42); val ka = 1 - Math.exp(-1.0 / 7)
        val v = Verdict.compute(base.copy(days = base.days.map { if (it.date == base.today) it.copy(ctl = it.ctl + 600 * kc, atl = it.atl + 600 * ka) else it }))!!
        assertEquals("the recommendation still comes from yesterday", Verdict.Call.PUSH, v.call)
        assertTrue(v.reasons.toString(), v.reasons.any { it.second.startsWith("Today's plan takes Form to") && it.second.endsWith("(High risk)") })
        assertTrue(Verdict.compute(snapWith(50.5, -2.0))!!.reasons.none { it.second.startsWith("Today's plan") })
    }

    @Test fun thisWeekChartKeepsAWeekOfHistory() {
        val t = LocalDate.now()
        val days = (30 downTo 0).map { Day(t.minusDays(it.toLong()).toString(), 50.0, 52.0) }
        val snap = Snapshot(1L, t.toString(), days, emptyList())
        val hist = WidgetRenderer.chartSeries(snap, Periods.THIS_WEEK, fresh = false).first
        val lastSunday = t.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY)).minusDays(1)
        assertTrue("at least 7 days back: ${hist.first().date}", hist.first().date <= t.minusDays(7).toString())
        assertTrue("and never later than last Sunday", hist.first().date <= lastSunday.toString())
        assertEquals(t.toString(), hist.last().date)
    }

    // ---- 2nd week after an A race: relaxed limits, judged, with a borderline pass
    private fun relaxedWeek(formPct: Double, rise: Boolean, withRace: Boolean = true): Streaks.WeekResult {
        val t = LocalDate.now()
        val monday = t.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY)).minusWeeks(3)
        val race = Race(monday.minusDays(8).toString(), "Town A Half", "Run", "RACE_A")   // the Sunday before the 1st week after
        val days = (150 downTo 0).map {
            val d = t.minusDays(it.toLong())
            val k = java.time.temporal.ChronoUnit.DAYS.between(monday, d).toInt()
            when {
                k in 0..5 -> { val c = 50.0 + (if (rise) 0.3 * (k + 1) else 0.0); Day(d.toString(), c, c * (1 - formPct / 100)) }
                k == 6 -> { val c = 50.0 + (if (rise) 1.8 else 0.0); Day(d.toString(), c, c * 1.01) }   // exit Form -1 %
                else -> Day(d.toString(), 50.0, 52.0)
            }
        }
        Prefs.saveSnapshot(ctx, Snapshot(System.currentTimeMillis(), t.toString(), days, emptyList(), races = if (withRace) listOf(race) else emptyList(), formPercent = true), days.size)
        try { return Streaks.compute(ctx)!!.weeks.first { it.monday == monday } } finally { FormCalc.percent = false }
    }

    @Test fun secondWeekAfterAnARaceIsJudgedOnRelaxedLimits() {
        val w = relaxedWeek(12.0, rise = true)
        assertEquals(w.reasons.toString(), true, w.passed)
        assertTrue(w.kind, w.kind == "2nd week after Town A Half (relaxed)" && w.relaxed)
        assertTrue("within 2 points of the +12 % limit is a borderline pass", w.borderline)
        assertTrue(w.reasons.toString(), w.reasons.any { it.startsWith("Form +10% (limit +12%)") })
        assertTrue(w.reasons.first().startsWith("Relaxed limits"))
        // Comfortably inside the limits: a pass, not borderline. +7 % average Form would fail the normal Grey-zone rule
        val easy = relaxedWeek(7.0, rise = true)
        assertEquals(true, easy.passed); assertFalse(easy.borderline)
        val normal = relaxedWeek(7.0, rise = true, withRace = false)
        assertEquals("without the race the +5 % limit applies", false, normal.passed)
        assertTrue(normal.reasons.toString(), normal.reasons.any { it.startsWith("Average Form +6%") && it.contains("Grey zone is −10% to +5%") })
    }

    @Test fun secondWeekMustBuildFitnessAndStaysWithinTheLimit() {
        val flat = relaxedWeek(7.0, rise = false)
        assertEquals(false, flat.passed)
        assertTrue(flat.reasons.toString(), flat.reasons.any { it.startsWith("Fitness must rise") })
        val fresh = relaxedWeek(16.0, rise = true)
        assertEquals(false, fresh.passed)
        assertTrue(fresh.reasons.toString(), fresh.reasons.any { it.startsWith("Average Form") && it.contains("limit −10% to +12%") })
    }

    // ---- Streaks: steady balanced training passes every week; a week gone fresh fails
    private fun seedSeries(days: List<Day>, races: List<Race> = emptyList()) {
        Prefs.saveSnapshot(ctx, Snapshot(System.currentTimeMillis(), LocalDate.now().toString(), days, emptyList(), races = races), days.size)
    }

    @Test fun taperNeverEndsStreaks() {
        val t = LocalDate.now()
        // Steady block, then a 10-day B-race taper where Fitness drops well below the race floor
        val race = Race(t.plusDays(2).toString(), "Half", "Run", "RACE_B")
        seedSeries((150 downTo 0).map {
            val d = t.minusDays(it.toLong())
            val taper = it <= 8
            Day(d.toString(), if (taper) 50.0 - (9 - it) * 1.5 else 50.0, if (taper) 25.0 else 52.0)
        }, listOf(race))
        val s = Streaks.compute(ctx)!!
        // ~91 judged days incl. 9 taper days, which count as passed: one unbroken streak
        assertTrue("day streak survives the taper: ${s.dayStreak}", s.dayStreak >= 88)
        assertEquals("never broken", s.bestDayStreak, s.dayStreak)
        assertTrue("taper days aren't failures", s.days.takeLast(8).none { it.status == Streaks.Status.RED })
        val taperWeeks = s.weeks.filter { it.kind == "taper / race week" }
        assertTrue("taper weeks count as passed", taperWeeks.isNotEmpty() && taperWeeks.all { it.passed == true })
    }

    @Test fun steadyWeeksPass() {
        val t = LocalDate.now()
        seedSeries((150 downTo 0).map { Day(t.minusDays(it.toLong()).toString(), 50.0, 52.0) })   // Form −2, Fatigue 104 %
        val s = Streaks.compute(ctx)!!
        val done = s.weeks.filter { it.complete && it.passed != null }
        assertTrue(done.size >= 8)
        assertTrue("all steady weeks pass: ${done.filter { it.passed == false }.map { it.reasons }}", done.all { it.passed == true })
        assertTrue(s.weekStreak >= done.size - 1)
    }

    @Test fun freshWeekFails() {
        val t = LocalDate.now()
        val badMonday = t.minusWeeks(3).with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
        seedSeries((150 downTo 0).map {
            val d = t.minusDays(it.toLong())
            val fresh = !d.isBefore(badMonday) && d.isBefore(badMonday.plusDays(7))
            Day(d.toString(), 50.0, if (fresh) 30.0 else 52.0)  // Form +20 that week
        })
        val s = Streaks.compute(ctx)!!
        val wk = s.weeks.first { it.monday == badMonday }
        assertEquals(false, wk.passed)
        assertNotNull(wk.reasons.firstOrNull())
    }

    // ---- Time in target
    @Test fun zonesIsLong() {
        assertTrue(Zones.isLong("1h easy", "2026-11-22", 70 * 60))
        assertFalse(Zones.isLong("1h easy", "2026-11-24", 60 * 60))
        assertTrue(Zones.isLong("2h progressive", "2026-11-21", 100 * 60))
        assertFalse(Zones.isLong("Half marathon race", "2026-11-22", 100 * 60))
        assertFalse(Zones.isLong("6'x5 repeats", "2026-11-25", 95 * 60))
        assertTrue(Zones.isLong("Easy run", "2026-11-25", 91 * 60))
    }

    private fun rawOf(name: String, time: List<Int>?, hr: List<Double>, vel: List<Double>): org.json.JSONObject {
        fun st(type: String, d: List<Number>) = org.json.JSONObject().put("type", type).put("data", org.json.JSONArray(d))
        val s = org.json.JSONArray().put(st("heartrate", hr)).put(st("velocity_smooth", vel))
        if (time != null) s.put(st("time", time))
        return org.json.JSONObject()
            .put("a", org.json.JSONObject().put("id", "x1").put("name", name).put("start_date_local", "2026-11-25T07:00:00").put("moving_time", 7200).put("distance", 20000.0))
            .put("s", s)
    }

    @Test fun zonesCompute() {
        val hr = List(300) { 120.0 } + List(200) { 140.0 } + List(100) { 160.0 }
        val vel = List(600) { 3.0 }
        val time = List(600) { it }
        val r = Zones.compute(rawOf("2h steady", time, hr, vel), 153.0, null)
        assertTrue(r.long)
        assertEquals(300.0, r.easySec, 1e-6); assertEquals(900.0, r.easyM, 1e-6)
        assertEquals(200.0, r.longSec, 1e-6); assertEquals(600.0, r.longM, 1e-6)
        val e = Zones.compute(rawOf("Tuesday jog", time, hr.map { it }, vel).also { it.getJSONObject("a").put("moving_time", 3000) }, 153.0, null)
        assertFalse(e.long); assertEquals(0.0, e.longSec, 0.0); assertEquals(300.0, e.easySec, 1e-6)
        // a 60 s pause (gap in the time stream) adds at most 5 s
        val gap = List(10) { it } + List(10) { 70 + it }
        val g = Zones.compute(rawOf("Easy", gap, List(20) { 100.0 }, List(20) { 3.0 }), 153.0, null)
        assertEquals(9.0 + 5.0 + 9.0 + 1.0, g.easySec, 1e-9)
    }

    private fun bandRaw(name: String, counts: List<Int>): org.json.JSONObject {
        val reps = listOf(120.0, 130.0, 145.0, 160.0, 168.0, 173.0, 180.0)
        val hr = counts.indices.flatMap { i -> List(counts[i]) { reps[i] } }
        return rawOf(name, hr.indices.toList(), hr, List(hr.size) { 3.0 })
    }

    @Test fun bandBuckets() {
        assertEquals(listOf(0, 1, 1, 2, 3, 4, 5, 6),
            listOf(124.9, 125.0, 134.9, 135.0, 155.0, 165.0, 172.0, 175.0).map { Zones.bucket(it) })
    }

    @Test fun bandRowsFromCompute() {
        val counts = listOf(10, 20, 30, 40, 50, 60, 70)
        val r = Zones.compute(bandRaw("Easy", counts), 153.0, null)
        assertEquals(counts.map { it.toDouble() }, r.bandSec)
        assertEquals(counts.map { it * 3.0 }, r.bandM)
        val rows = Zones.bandRows(r.bandSec, r.bandM).associateBy { it.label }
        val exp = mapOf("Under 125" to 10, "Under 135" to 30, "135–155" to 30, "155–165" to 40, "165–172" to 50,
            "155–172" to 90, "165–175" to 110, "Over 172" to 130)
        assertEquals(8, rows.size)
        for ((l, n) in exp) {
            assertEquals(l, n.toDouble(), rows[l]!!.sec, 1e-9)
            assertEquals(l, n * 3.0, rows[l]!!.m, 1e-9)
            assertEquals(l, n / 280.0 * 100, rows[l]!!.pct, 1e-9)
        }
        assertTrue(rows["155–172"]!!.emphasised)
        assertEquals(100.0, rows["Under 135"]!!.pct + rows["135–155"]!!.pct + rows["155–172"]!!.pct + rows["Over 172"]!!.pct, 1.0)
        assertTrue(Zones.bandRows(List(7) { 0.0 }, List(7) { 0.0 }).all { it.pct == 0.0 })
    }

    @Test fun bandsCountForRaces() {
        val r = Zones.compute(bandRaw("Half marathon race", listOf(0, 0, 0, 0, 100, 0, 0)), 153.0, null)
        assertEquals(100.0, r.bandSec[4], 1e-9)
    }

    @Test fun bandsLongOnlyAndJson() {
        val z = List(7) { 1.0 }
        val a = Zones.Run("a", "2026-11-23", "Easy", 3000, 9000.0, false, false, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, z, z)
        val b = Zones.Run("b", "2026-11-24", "2h steady", 7200, 20000.0, false, true, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, List(7) { 2.0 }, List(7) { 5.0 })
        val t = Zones.total(listOf(a, b), LocalDate.parse("2026-11-23"), LocalDate.parse("2026-11-29"))
        assertEquals(List(7) { 3.0 }, t.bandSec); assertEquals(List(7) { 6.0 }, t.bandM)
        assertEquals(List(7) { 2.0 }, t.longBandSec); assertEquals(List(7) { 5.0 }, t.longBandM)
        assertEquals(listOf(a, b), Zones.fromJson(Zones.toJson(listOf(a, b))))
        val old = """[{"id":"o","date":"2026-11-23","name":"Easy","seconds":10,"distance":1.0,"easySec":5.0}]"""
        val o = Zones.fromJson(old).single()
        assertEquals(List(7) { 0.0 }, o.bandSec); assertEquals(List(7) { 0.0 }, o.bandM)
    }

    @Test fun zonesSubtFixture() {
        val r = Zones.compute(Fixture.workoutRaw(), 153.0, null)
        assertTrue(r.subt)
        assertEquals(1440.0 - 4 * 5, r.subtWorkSec, 6.0)   // 4 reps, first 5 s of each left out
        assertTrue(r.subtInSec > 0 && r.subtInSec <= r.subtWorkSec)
        assertTrue(r.subtInM > 0)
    }

    @Test fun trainingMixSubtFixture() {
        val r = Zones.compute(Fixture.workoutRaw(), 153.0, null)
        assertEquals(5, r.mixSec.size); assertEquals(5, r.mixM.size)
        assertTrue(r.mixSec.all { it >= 0.0 } && r.mixM.all { it >= 0.0 })
        assertEquals(r.catSec.sum(), r.mixSec.sum(), 1e-6)
        assertTrue(r.mixSec[Zones.MIX_SUBT] > 0.0)
        assertTrue(r.subtOverSec > 0.0)
        assertEquals(r.subtOverSec, r.mixSec[Zones.MIX_ABOVE], 1e-6)
        assertEquals(r, Zones.fromJson(Zones.toJson(listOf(r))).single())
        val t = Zones.total(listOf(r), LocalDate.now().minusDays(30), LocalDate.now())
        assertEquals(r.mixSec, t.mixSec)
    }

    @Test fun trainingMixEasyAndInBetween() {
        // CP 300 W: 150 W is 50 % of CP
        fun run(name: String, hr: Double, watts: Double): Zones.Run {
            val raw = rawOf(name, List(600) { it }, List(600) { hr }, List(600) { 3.0 }).also {
                it.getJSONArray("s").put(org.json.JSONObject().put("type", "watts").put("data", org.json.JSONArray(List(600) { watts })))
                it.getJSONObject("a").put("moving_time", 600)
            }
            return Zones.compute(raw, 153.0, 300.0)
        }
        val easy = run("Tuesday jog", 140.0, 150.0)
        assertEquals(600.0, easy.mixSec[Zones.MIX_EASY], 1e-6)
        assertEquals(1800.0, easy.mixM[Zones.MIX_EASY], 1e-6)
        val hi = run("Tuesday jog", 150.0, 150.0)
        assertEquals(600.0, hi.mixSec[Zones.MIX_BETWEEN], 1e-6)
        val pw = run("Tuesday jog", 140.0, 220.0)   // 73 % of CP
        assertEquals(600.0, pw.mixSec[Zones.MIX_BETWEEN], 1e-6)
        val lt1 = run("Long run", 150.0, 150.0)
        assertEquals(600.0, lt1.mixSec[Zones.MIX_LT1], 1e-6)
        val race = run("Spring 10K race", 175.0, 280.0)
        assertEquals(600.0, race.mixSec[Zones.MIX_ABOVE], 1e-6)
    }

    @Test fun zonesJsonAndTotals() {
        val a = Zones.Run("a", "2026-11-23", "Easy", 3000, 9000.0, false, false, 0.0, 0.0, 0.0, 100.0, 300.0, 0.0, 0.0)
        val b = Zones.Run("b", "2026-11-29", "2h steady", 7200, 20000.0, false, true, 0.0, 0.0, 0.0, 50.0, 150.0, 400.0, 1200.0)
        val c = Zones.Run("c", "2026-11-30", "SubT", 3600, 9000.0, true, false, 900.0, 3000.0, 1200.0, 10.0, 30.0, 0.0, 0.0)
        assertEquals(listOf(a, b, c), Zones.fromJson(Zones.toJson(listOf(a, b, c))))
        val t = Zones.total(listOf(a, b, c), LocalDate.parse("2026-11-23"), LocalDate.parse("2026-11-29"))
        assertEquals(2, t.runs); assertEquals(150.0, t.easySec, 1e-9); assertEquals(400.0, t.longSec, 1e-9); assertEquals(0.0, t.subtInSec, 0.0)
        val w = Zones.weekly(listOf(a, b, c), 12, LocalDate.parse("2026-11-26"))
        assertEquals(12, w.size)
        assertTrue(w.all { it.first.dayOfWeek == java.time.DayOfWeek.MONDAY })
        assertEquals(LocalDate.parse("2026-11-23"), w.last().first)
        assertEquals(LocalDate.parse("2026-09-07"), w.first().first)
        assertEquals(2, w.last().second.runs)
    }

    // ---- Your numbers override intervals.icu, and only for today
    @Test fun todayOverrides() {
        Prefs.setRhrOverride(ctx, 61.0)
        assertEquals(61.0, Prefs.rhrOverride(ctx)!!, 1e-9)
        ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE).edit()
            .putString("rhr_override_date", LocalDate.now().minusDays(1).toString()).commit()
        assertNull("yesterday's entry doesn't carry over", Prefs.rhrOverride(ctx))
    }

    // ---- Under / in / over, 45/15 reps, test efforts, stops

    private class Seg(val type: String, val sec: Int, val w: Double, val v: Double = 3.7, val hr: Double = 150.0, val lead: Int = 0, val stopAt: Int = -1, val stopLen: Int = 0)

    private fun pw(lo: Int, hi: Int, dur: Int) = org.json.JSONObject().put("duration", dur).put("power", org.json.JSONObject().put("start", lo).put("end", hi).put("units", "%ftp"))
    private fun grp(n: Int, vararg st: org.json.JSONObject) = org.json.JSONObject().put("reps", n).put("steps", org.json.JSONArray().apply { st.forEach { put(it) } })

    private fun buildRaw(segs: List<Seg>, steps: List<org.json.JSONObject>, name: String = "x", type: String = "Run"): org.json.JSONObject {
        val watts = org.json.JSONArray(); val hr = org.json.JSONArray(); val vel = org.json.JSONArray(); val time = org.json.JSONArray()
        val ivs = org.json.JSONArray()
        var t = 0
        for (g in segs) {
            val start = t; var sum = 0.0; var dist = 0.0
            repeat(g.sec) { i ->
                val stop = g.stopAt >= 0 && i >= g.stopAt && i < g.stopAt + g.stopLen
                val w = if (stop) 0.0 else if (i < g.lead) 200.0 else g.w
                val v = if (stop) 0.0 else g.v
                watts.put(w); hr.put(g.hr); vel.put(v); time.put(t); sum += w; dist += v; t++
            }
            ivs.put(org.json.JSONObject().put("type", if (g.type == "WORK") "WORK" else "RECOVERY").put("start_index", start).put("end_index", t)
                .put("moving_time", g.sec).put("elapsed_time", g.sec).put("distance", dist).put("average_watts", sum / g.sec)
                .put("average_heartrate", g.hr).put("average_speed", dist / g.sec))
        }
        fun st(ty: String, d: org.json.JSONArray) = org.json.JSONObject().put("type", ty).put("data", d)
        return org.json.JSONObject()
            .put("a", org.json.JSONObject().put("id", "t1").put("name", name).put("type", type).put("start_date_local", "2026-11-20T07:00:00")
                .put("moving_time", t).put("distance", 10000.0).put("icu_ftp", 350.0))
            .put("i", org.json.JSONObject().put("icu_intervals", ivs))
            .put("s", org.json.JSONArray().put(st("time", time)).put(st("watts", watts)).put(st("heartrate", hr)).put(st("velocity_smooth", vel)))
            .put("e", org.json.JSONObject().put("id", 1).put("workout_doc", org.json.JSONObject().put("steps", org.json.JSONArray().apply { steps.forEach { put(it) } })))
    }

    @Test fun underInOverAddUp() {
        val det = WorkoutDetail.fromRaw(Fixture.workoutRaw(), null)
        for (st in det.steps.filter { it.isWork }) {
            assertEquals(1.0, st.under!! + st.inT!! + st.over!!, 1e-9)
            assertEquals((st.seconds - WorkoutDetail.RAMP).toDouble(), st.underSec + st.inSec + st.overSec, 1e-9)
            assertEquals(st.inT!!, st.inTarget!!, 0.0)
            assertEquals(st.inT!! + st.over!!, st.inOrOver!!, 1e-9)
            assertTrue(st.underM >= 0 && st.inM > 0)
        }
        val wk = det.work!!
        assertEquals(1.0, wk.under!! + wk.inT!! + wk.over!!, 1e-9)
        assertEquals(det.steps.filter { it.isWork }.sumOf { it.inSec }, wk.inSec, 1e-9)
        // Totals count the full work time: the skipped first 5 s of each rep count as under
        assertEquals(wk.underSec + wk.inSec + wk.overSec, 4.0 * 360, 1e-9)
        // heart rate on the work: bands cover the work-step samples, with no ramp skipped
        val hn = det.steps.filter { it.isWork }.sumOf { it.hrN }
        assertEquals(4.0 * 360, hn, 1e-9)
        assertTrue(wk.hrA!!.sec <= wk.hrB!!.sec + 1e-9)
        assertEquals(wk.hrB!!.sec / hn, wk.hrB!!.frac, 1e-9)
    }

    @Test fun constantPowerAboveRangeIsOver() {
        // 90–95 % of 350 = 315–332.5; 400 W is over for the whole rep
        val raw = buildRaw(listOf(Seg("WORK", 300, 400.0)), listOf(pw(90, 95, 300)))
        val st = WorkoutDetail.fromRaw(raw, null).steps.single()
        assertTrue(st.isWork)
        assertEquals(1.0, st.over!!, 1e-9); assertEquals(0.0, st.inT!!, 1e-9); assertEquals(0.0, st.under!!, 1e-9)
        assertEquals(295.0 * 3.7, st.overM, 1e-6)
    }

    @Test fun shortRepsJudgedRaw() {
        val doc = listOf(pw(55, 68, 600).put("warmup", true), grp(18, pw(105, 110, 45), pw(40, 55, 15)))
        val plan = WorkoutDetail.flattenPlan(org.json.JSONObject().put("steps", org.json.JSONArray().apply { doc.forEach { put(it) } }), 350.0)
        assertEquals(18, plan.count { it.kind == WorkoutDetail.Kind.WORK })
        assertTrue("45 s reps are work, not tests", plan.none { it.kind == WorkoutDetail.Kind.TEST })
        // 3 s at 200 W, then 375 W (105–110 % = 367.5–385): raw judging counts those 3 s as under, nothing is skipped
        val segs = mutableListOf(Seg("REC", 600, 200.0))
        repeat(18) { segs += Seg("WORK", 45, 375.0, lead = 3); segs += Seg("REC", 15, 160.0) }
        val det = WorkoutDetail.fromRaw(buildRaw(segs, doc, name = "18 x 45/15 repeats"), null)
        val reps = det.steps.filter { it.isWork }
        assertEquals(18, reps.size)
        for (r in reps) {
            assertEquals(3.0, r.underSec, 1e-9); assertEquals(42.0, r.inSec, 1e-9); assertEquals(0.0, r.overSec, 1e-9)
            assertEquals(200.0, r.power.min!!, 1e-9)      // raw: no smoothing, no ramp skip
        }
        assertEquals(18 * 45.0, det.work!!.underSec + det.work!!.inSec + det.work!!.overSec, 1e-9)
        // and Zones judges them the same way
        val z = Zones.compute(buildRaw(segs, doc, name = "6'x18 repeats SubT"), 153.0, null)
        assertEquals(18 * 45.0, z.subtWorkSec, 1e-9)
        assertEquals(18 * 42.0, z.subtInSec, 1e-9)
    }

    @Test fun testEffortsAreSeparate() {
        val doc = org.json.JSONObject().put("steps", org.json.JSONArray()
            .put(pw(55, 70, 900).put("warmup", true))
            .put(pw(112, 120, 180)).put(pw(44, 70, 300))
            .put(grp(3, pw(88, 91, 600), pw(40, 60, 120)))
            .put(pw(55, 70, 900).put("cooldown", true)))
        val plan = WorkoutDetail.flattenPlan(doc, 350.0)
        assertEquals(WorkoutDetail.Kind.TEST, plan.first { it.seconds == 180 }.kind)
        assertEquals(3, plan.count { it.seconds == 600 && it.kind == WorkoutDetail.Kind.WORK })
        // the same session with only the test and the reps built end to end: the test isn't in the work summary
        val segs = listOf(Seg("REC", 900, 200.0), Seg("WORK", 180, 400.0), Seg("REC", 300, 200.0)) +
            (0 until 3).flatMap { listOf(Seg("WORK", 600, 312.0), Seg("REC", 120, 170.0)) } + Seg("REC", 900, 200.0)
        val det = WorkoutDetail.fromRaw(buildRaw(segs, listOf(pw(55, 70, 900).put("warmup", true), pw(112, 120, 180), pw(44, 70, 300),
            grp(3, pw(88, 91, 600), pw(40, 60, 120)), pw(55, 70, 900).put("cooldown", true))), null)
        assertEquals(1, det.tests.size)
        assertEquals(3, det.work!!.count)
        assertEquals(1800, det.work!!.seconds)
        assertTrue(det.work!!.power.avg!! < 320)
    }

    @Test fun minValuesIgnoreStops() {
        // 300 s rep at 330 W with a 20 s stop (speed 0, watts 0) in the middle
        val raw = buildRaw(listOf(Seg("WORK", 300, 330.0, stopAt = 100, stopLen = 20)), listOf(pw(90, 95, 300)))
        val det = WorkoutDetail.fromRaw(raw, null)
        val st = det.steps.single()
        assertEquals(330.0, st.power.min!!, 1e-6)                    // the stop doesn't set the minimum
        assertEquals(330.0 * 280 / 300, st.power.avg!!, 1e-6)        // but the average still includes it
        assertEquals(3.7, st.speed.min!!, 1e-6)
        assertEquals(20, det.stoppedSec)
        assertEquals(330.0, det.power.min!!, 1e-6)
        // rides keep their stops
        val ride = buildRaw(listOf(Seg("WORK", 300, 330.0, stopAt = 100, stopLen = 20)), listOf(pw(90, 95, 300)), type = "Ride")
        assertEquals(0, WorkoutDetail.fromRaw(ride, null).stoppedSec)
    }

    @Test fun zonesSubtUnderOverTotals() {
        // 400 W is over 315–332.5 for the whole rep: everything judged is "over"
        val raw = buildRaw(listOf(Seg("WORK", 300, 400.0)), listOf(pw(90, 95, 300)), name = "5'x1 repeats")
        val r = Zones.compute(raw, 153.0, null)
        assertEquals(295.0, r.subtWorkSec, 1e-9)
        assertEquals(295.0, r.subtOverSec, 1e-9); assertEquals(0.0, r.subtInSec, 0.0); assertEquals(0.0, r.subtUnderSec, 0.0)
        assertEquals(295.0 * 3.7, r.subtOverM, 1e-6)
        assertEquals(r.subtWorkSec, r.subtUnderSec + r.subtInSec + r.subtOverSec, 1e-9)
        assertEquals(listOf(r), Zones.fromJson(Zones.toJson(listOf(r))))
        val t = Zones.total(listOf(r, r), LocalDate.parse("2026-11-16"), LocalDate.parse("2026-11-22"))
        assertEquals(590.0, t.subtOverSec, 1e-9); assertEquals(2 * 295.0 * 3.7, t.subtOverM, 1e-6)
    }

    // ---- Categories and the load split

    @Test fun categoriesAddUp() {
        // fixture 6'x4: every sample in a category; SubT = the four work steps, whole length
        val r = Zones.compute(Fixture.workoutRaw(), 153.0, null)
        assertEquals(2880.0, r.catSec.sum(), 1e-9)
        assertEquals(4 * 360.0, r.catSec[Zones.SUBT], 1e-9)
        assertTrue(r.catSec[Zones.EASY] > 0)
        assertEquals(r.catSec.sum() > 0, r.catM.sum() > 0)
        // hand-built easy run: 300 s under 135, 200 s at 140 (under LT1 153), 100 s at 160
        val hr = List(300) { 120.0 } + List(200) { 140.0 } + List(100) { 160.0 }
        val e = Zones.compute(rawOf("Tuesday jog", List(600) { it }, hr, List(600) { 3.0 }), 153.0, null)
        assertEquals(listOf(300.0, 200.0, 0.0, 100.0), e.catSec)
        assertEquals(listOf(900.0, 600.0, 0.0, 300.0), e.catM)
        assertEquals(e, Zones.fromJson(Zones.toJson(listOf(e))).single())
    }

    @Test fun subtWorkStepsAndTestsInCategories() {
        val segs = listOf(Seg("REC", 900, 200.0), Seg("WORK", 180, 400.0), Seg("REC", 300, 200.0)) +
            (0 until 3).flatMap { listOf(Seg("WORK", 600, 312.0), Seg("REC", 120, 170.0)) } + Seg("REC", 900, 200.0)
        val doc = listOf(pw(55, 70, 900).put("warmup", true), pw(112, 120, 180), pw(44, 70, 300),
            grp(3, pw(88, 91, 600), pw(40, 60, 120)), pw(55, 70, 900).put("cooldown", true))
        val r = Zones.compute(buildRaw(segs, doc, name = "10'x3 repeats"), 153.0, null)
        assertEquals(4440.0, r.catSec.sum(), 1e-9)
        assertEquals(1800.0, r.catSec[Zones.SUBT], 1e-9)      // the three 10' reps, nothing else
        assertEquals(180.0, r.catSec[Zones.OTHER], 1e-9)      // the test effort
        assertEquals(4440.0 - 1980.0, r.catSec[Zones.STEADY], 1e-9)   // HR 150: between 135 and LT1
    }

    @Test fun loadSplitAddsUp() {
        val run = Zones.Run("a", "2026-11-23", "x", 0, 0.0, false, false, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, catSec = listOf(600.0, 0.0, 1200.0, 0.0))
        // weights 0.42 and 0.86: 252 : 1032
        assertEquals(listOf(20, 0, 80, 0), Zones.loadSplit(100, listOf(run), 0).toList())
        assertEquals(listOf(18, 0, 72, 10), Zones.loadSplit(100, listOf(run), 10).toList())
        for (load in listOf(0, 1, 7, 33, 100, 251)) for (free in listOf(0, 3, 500)) {
            val p = Zones.loadSplit(load, listOf(run, run.copy(catSec = listOf(10.0, 700.0, 50.0, 300.0))), free)
            assertEquals(4, p.size); assertEquals(load, p.sum()); assertTrue(p.all { it >= 0 })
        }
        // no runs: everything is OTHER
        assertEquals(listOf(0, 0, 0, 64), Zones.loadSplit(64, emptyList(), 0).toList())
        assertEquals(listOf(0, 0, 0, 64), Zones.loadSplit(64, emptyList(), 20).toList())
    }

    @Test fun splitBarsStackWithSameHeight() {
        val d = LocalDate.parse("2026-11-18")
        val wk = listOf(Workout("x", "Run", 3000, 40, 9000.0, WorkoutStatus.DONE, date = d.toString(), plannedLoad = 40))
        fun col(split: Map<String, IntArray>?): List<Int> {
            val bmp = Charts.rangeBars(wk, LocalDate.parse("2026-11-16"), LocalDate.parse("2026-11-22"), LocalDate.parse("2026-11-24"), 700, 400, 1f, 10, split)
            val x = (700 / 7 * 2 + 700 / 14)
            return (0 until 400).map { bmp.getPixel(x, it) }
        }
        val plain = col(null); val stacked = col(mapOf(d.toString() to intArrayOf(10, 0, 30, 0)))
        val green = Charts.SPLIT_COLORS[0]; val orange = Charts.SPLIT_COLORS[2]
        assertTrue(plain.none { it == orange })
        assertTrue(stacked.contains(green) && stacked.contains(orange))
        // the bar spans the same rows with or without the split
        fun rows(c: List<Int>, vararg k: Int) = c.indices.filter { c[it] in k }
        val p = rows(plain, green); val q = rows(stacked, green, orange)
        assertTrue("top ${p.first()} vs ${q.first()}", kotlin.math.abs(p.first() - q.first()) <= 2)
        assertTrue("bottom ${p.last()} vs ${q.last()}", kotlin.math.abs(p.last() - q.last()) <= 2)
    }

    // ---- Coach: rule-based read-outs and the hand-off prompt
    private fun coachLine(r: Coach.Readout, needle: String) = r.lines.firstOrNull { it.text.contains(needle, ignoreCase = true) }
    private fun ctlDays(n: Int = 43, f: (Int) -> Double) =
        (0 until n).map { i -> Day(LocalDate.now().minusDays((n - 1 - i).toLong()).toString(), f(i), f(i) - 5.0) }

    @Test fun coachWorkoutReadout() {
        val det = WorkoutDetail.fromRaw(Fixture.workoutRaw(), null)
        val r = Coach.workout(det, null)
        assertTrue(r.lines.isNotEmpty() && r.lines.size <= 5)
        val share = det.work!!.inOrOver!!
        val line = coachLine(r, "on or over target")!!
        val expected = if (share >= 0.85) Coach.Level.GOOD else if (share >= 0.70) Coach.Level.WATCH else Coach.Level.ACT
        assertEquals(expected, line.level)
        assertTrue(line.text, line.text.contains("${Math.round(share * 100)}%"))
        for (n in 1..4) assertTrue("data lists rep $n", r.data.contains("Work rep $n"))
        assertEquals(3, r.questions.size)
    }

    @Test fun coachWorkoutFade() {
        val raw = Fixture.workoutRaw()
        val ivs = raw.getJSONObject("i").getJSONArray("icu_intervals")
        val work = (0 until ivs.length()).map { ivs.getJSONObject(it) }.filter { it.getString("type") == "WORK" }
        val firstAvg = work.first().getDouble("average_watts")
        val last = work.last()
        // the last rep 5% under the first rep (the best of the first half is the second rep, 324 W): more than 2% under it
        val factor = firstAvg * 0.95 / last.getDouble("average_watts")
        last.put("average_watts", firstAvg * 0.95)
        val streams = raw.getJSONArray("s")
        for (i in 0 until streams.length()) {
            val st = streams.getJSONObject(i)
            if (st.getString("type") != "watts") continue
            val data = st.getJSONArray("data")
            for (k in last.getInt("start_index") until last.getInt("end_index")) data.put(k, data.getDouble(k) * factor)
        }
        val r = Coach.workout(WorkoutDetail.fromRaw(raw, null), null)
        val faded = coachLine(r, "faded")
        assertNotNull(r.lines.toString(), faded)
        assertEquals(Coach.Level.WATCH, faded!!.level)
        // the unmodified fixture builds from rep to rep: no fade, and the held line names the halves
        val fine = Coach.workout(WorkoutDetail.fromRaw(Fixture.workoutRaw(), null), null)
        assertNull(coachLine(fine, "faded"))
        assertNotNull(fine.lines.toString(), coachLine(fine, "second half"))
        assertNull("the old first-vs-last wording is gone", coachLine(fine, "for the first"))
    }

    @Test fun coachWorkoutHrNear165() {
        val det = WorkoutDetail.fromRaw(Fixture.workoutRaw(), null)
        val bands = det.work!!.hrBandSec!!
        assertEquals(4, bands.size)
        assertTrue(bands.sum() > 0)
        val r = Coach.workout(det, null)
        val line = coachLine(r, "HR vs 165")
        if (coachLine(r, "HR stayed under 172") != null) assertNotNull(r.lines.toString(), line) else assertNull(line)
    }

    /** One lap of a made-up run: type, seconds, watts, HR. */
    private fun lapRaw(laps: List<Triple<String, Int, Double>>): org.json.JSONObject {
        val watts = org.json.JSONArray(); val hr = org.json.JSONArray(); val vel = org.json.JSONArray(); val time = org.json.JSONArray()
        val ivs = org.json.JSONArray()
        var t = 0
        for ((type, sec, w) in laps) {
            val start = t
            repeat(sec) { watts.put(w); hr.put(if (type == "WORK") 160.0 else 130.0); vel.put(w / 350.0 * 3.75); time.put(t); t++ }
            ivs.put(org.json.JSONObject().put("type", type).put("start_index", start).put("end_index", t).put("moving_time", sec).put("elapsed_time", sec)
                .put("distance", sec * w / 350.0 * 3.75).put("average_watts", w).put("average_heartrate", if (type == "WORK") 160.0 else 130.0)
                .put("max_heartrate", 165.0).put("average_speed", w / 350.0 * 3.75))
        }
        fun pstep(lo: Int, hi: Int, dur: Int) = org.json.JSONObject().put("duration", dur).put("power", org.json.JSONObject().put("start", lo).put("end", hi).put("units", "%ftp"))
        val doc = org.json.JSONObject().put("steps", org.json.JSONArray()
            .put(pstep(55, 68, 900).put("warmup", true))
            .put(org.json.JSONObject().put("reps", 6).put("steps", org.json.JSONArray().put(pstep(90, 95, 360)).put(pstep(40, 55, 60))))
            .put(pstep(55, 65, 900).put("cooldown", true)))
        fun st(type: String, data: org.json.JSONArray) = org.json.JSONObject().put("type", type).put("data", data)
        return org.json.JSONObject()
            .put("a", org.json.JSONObject().put("id", "i777").put("name", "6'x6 SubT").put("type", "Run").put("start_date_local", "2026-12-10T07:30:00")
                .put("moving_time", t).put("distance", 12000.0).put("icu_ftp", 350.0).put("paired_event_id", 9))
            .put("i", org.json.JSONObject().put("icu_intervals", ivs))
            .put("s", org.json.JSONArray().put(st("time", time)).put(st("watts", watts)).put(st("heartrate", hr)).put(st("velocity_smooth", vel)))
            .put("e", org.json.JSONObject().put("id", 9).put("workout_doc", doc))
    }

    @Test fun strayTrailingLapJoinsTheCooldown() {
        val laps = mutableListOf(Triple("WARMUP", 900, 215.0))
        repeat(6) { laps += Triple("WORK", 360, 320.0); laps += Triple("RECOVERY", 60, 170.0) }
        laps += Triple("COOLDOWN", 652, 200.0)      // 10:52 of the 15:00 cool-down...
        laps += Triple("RECOVERY", 1, 100.0)        // ...then a 1 s lap
        val det = WorkoutDetail.fromRaw(lapRaw(laps), null)
        assertEquals(14, det.steps.size)
        assertEquals("one cool-down, not two", 1, det.steps.count { it.kind == WorkoutDetail.Kind.COOLDOWN })
        val cd = det.steps.last()
        assertEquals(WorkoutDetail.Kind.COOLDOWN, cd.kind)
        assertEquals(653, cd.seconds)
        assertEquals("time-weighted power", (200.0 * 652 + 100.0) / 653, cd.power.avg!!, 0.01)
        assertEquals(6, det.steps.count { it.isWork })
        assertFalse(Coach.workout(det, null).data.contains("0:01"))
        // a short lap in the middle is left alone, and so is a long last lap
        val keep = laps.dropLast(1)
        assertEquals(14, WorkoutDetail.fromRaw(lapRaw(keep), null).steps.size)
    }

    @Test fun mergeTrailingLapsOnlyTouchesShortEnds() {
        fun lap(sec: Int, w: Double) = org.json.JSONObject().put("moving_time", sec).put("distance", sec * 3.0).put("average_watts", w).put("average_heartrate", 100.0 + w / 10).put("end_index", sec)
        val m = WorkoutDetail.mergeTrailingLaps(listOf(lap(600, 200.0), lap(29, 300.0)))
        assertEquals(1, m.size)
        assertEquals(629.0, m[0].getDouble("moving_time"), 1e-9)
        assertEquals((200.0 * 600 + 300.0 * 29) / 629, m[0].getDouble("average_watts"), 1e-9)
        assertEquals(29.0, m[0].getDouble("end_index"), 1e-9)
        assertEquals(2, WorkoutDetail.mergeTrailingLaps(listOf(lap(600, 200.0), lap(30, 300.0))).size)
        assertEquals(1, WorkoutDetail.mergeTrailingLaps(listOf(lap(5, 200.0))).size)
        // a short last lap the plan has a step for (a planned 15 s recovery) stays its own step
        assertEquals(2, WorkoutDetail.mergeTrailingLaps(listOf(lap(600, 200.0), lap(15, 300.0)), planSteps = 2).size)
        assertEquals(1, WorkoutDetail.mergeTrailingLaps(listOf(lap(600, 200.0), lap(15, 300.0)), planSteps = 1).size)
    }

    @Test fun coachLoadLines() {
        val rising = Coach.loadReadout(ctlDays { 40.0 + it * 10.0 / 42 })!!
        val up = coachLine(rising, "rising")!!
        assertEquals(Coach.Level.GOOD, up.level)
        assertTrue("slow rise is not a fast ramp", rising.lines.none { it.level == Coach.Level.ACT })
        val spike = Coach.loadReadout(ctlDays { if (it <= 36) 50.0 else 50.0 + (it - 36) })!!   // +6 in the last 7 days
        val ramp = coachLine(spike, "ramping fast")!!
        assertEquals(Coach.Level.ACT, ramp.level)
        val flat = Coach.loadReadout(ctlDays { 50.0 })!!
        assertEquals(Coach.Level.INFO, coachLine(flat, "holding")!!.level)
        val deep = Coach.loadReadout((0 until 43).map { Day(LocalDate.now().minusDays((42 - it).toLong()).toString(), 50.0, 50.0 + (if (it >= 36) 35.0 else 0.0)) })!!
        // intervals.icu's High risk zone (below −30): 7 of the last 14 days
        assertEquals(Coach.Level.WATCH, coachLine(deep, "High risk zone")!!.level)
        assertNull(Coach.loadReadout(ctlDays(10) { 50.0 }))
    }

    private fun totalWithEasyShare(share: Double): Zones.Total {
        val bands = listOf(share * 4000, share * 6000, 0.0, (1 - share) * 10000, 0.0, 0.0, 0.0)
        return Zones.Total(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 3, bandSec = bands, bandM = List(7) { 0.0 })
    }

    @Test fun coachWeekLines() {
        assertEquals(Coach.Level.WATCH, coachLine(Coach.weekReadout(totalWithEasyShare(0.30), "w")!!, "under 135")!!.level)
        assertEquals(Coach.Level.INFO, coachLine(Coach.weekReadout(totalWithEasyShare(0.50), "w")!!, "under 135")!!.level)
        assertEquals(Coach.Level.GOOD, coachLine(Coach.weekReadout(totalWithEasyShare(0.70), "w")!!, "under 135")!!.level)
        // lines with no data are left out
        val r = Coach.weekReadout(totalWithEasyShare(0.70), "w")!!
        assertNull(coachLine(r, "SubT:")); assertNull(coachLine(r, "Long-run aerobic")); assertNull(coachLine(r, "over 172"))
        // SubT share of work time on or over target: 600 in + 300 over of 1000
        val subt = Zones.Total(600.0, 0.0, 1000.0, 0.0, 0.0, 0.0, 0.0, 1, bandSec = List(7) { 100.0 }, bandM = List(7) { 0.0 }, subtOverSec = 300.0, subtUnderSec = 100.0)
        assertEquals(Coach.Level.GOOD, coachLine(Coach.weekReadout(subt, "w")!!, "SubT:")!!.level)
        val mid = Zones.Total(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1, bandSec = listOf(0.0, 100.0, 500.0, 0.0, 0.0, 0.0, 0.0), bandM = List(7) { 0.0 })
        assertEquals(Coach.Level.WATCH, coachLine(Coach.weekReadout(mid, "w")!!, "in-between")!!.level)
        assertNull(Coach.weekReadout(Zones.Total(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0), "w"))
    }

    @Test fun coachSubtTrendWording() {
        val real = Coach.trendLine(-2.0 / 60 to 0.5 / 60)!!
        assertTrue(real.text, real.text.contains("real improvement")); assertEquals(Coach.Level.GOOD, real.level)
        val noise = Coach.trendLine(-1.0 / 60 to 2.0 / 60)!!
        assertTrue(noise.text, noise.text.contains("within noise")); assertFalse(noise.text.contains("real improvement"))
        assertFalse("a real slowing is not an improvement", Coach.trendLine(2.0 / 60 to 0.5 / 60)!!.text.contains("real improvement"))
        assertNull(Coach.trendLine(null))
    }

    @Test fun coachTodayRestingHr() {
        Prefs.saveSnapshot(ctx, snapWith(51.0, -2.0), 60)
        assertEquals(Coach.Level.GOOD, coachLine(Coach.today(ctx)!!, "Resting HR")!!.level)
        Prefs.saveSnapshot(ctx, snapWith(54.0, -2.0), 60)       // about 3.5 above normal
        assertEquals(Coach.Level.WATCH, coachLine(Coach.today(ctx)!!, "Resting HR")!!.level)
        Prefs.saveSnapshot(ctx, snapWith(57.0, -2.0), 60)       // about 6.5 above
        assertEquals(Coach.Level.ACT, coachLine(Coach.today(ctx)!!, "Resting HR")!!.level)
        ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE).edit().clear().commit()
        assertNull(Coach.today(ctx))
    }

    @Test fun coachPrompt() {
        Fixture.seed(ctx)
        val det = WorkoutDetail.fromRaw(Fixture.workoutRaw(), null)
        val r = Coach.workout(det, null)
        val p = Coach.prompt(ctx, r, "What should I change next time?")
        val bg = Coach.background(ctx)
        assertTrue(p.startsWith("You are my running coach. Be direct and concise."))
        assertTrue(p.contains("ABOUT ME\n$bg"))
        assertTrue(p.contains("WHAT I'M LOOKING AT (${r.title})\n${r.data}"))
        for (l in r.lines) assertTrue(l.text, p.contains(l.text))
        assertTrue(p.endsWith("MY QUESTION\nWhat should I change next time?"))
        for (k in listOf("sub-3", "Stryd", "172", "135", "SubT", "intervals.icu", "CP / FTP", "351", "Current SubT pace")) assertTrue("background has $k", bg.contains(k))
        Prefs.setCoachTone(ctx, 1); assertTrue(Coach.prompt(ctx, r, "q").contains("Be encouraging but honest."))
        Prefs.setCoachTone(ctx, 2); assertTrue(Coach.prompt(ctx, r, "q").contains("Be analytical, show your reasoning."))
    }

    @Test fun coachReadoutsFromSeededData() {
        Fixture.seed(ctx)
        for ((name, r) in listOf("today" to Coach.today(ctx), "load" to Coach.load(ctx), "subt" to Coach.subt(ctx), "race" to Coach.race(ctx),
            "week" to Coach.week(ctx, LocalDate.now().minusDays(6), LocalDate.now()))) {
            assertNotNull("$name read-out", r)
            assertTrue("$name has 3-5 lines: ${r!!.lines}", r.lines.size in 3..5)
            assertEquals(3, r.questions.size)
            assertTrue(r.data.isNotBlank())
        }
    }

    // ---- coach notes
    private fun sampleNote() = CoachNotes.Note(
        "- Goal: sub-3\n- Weight: 80 kg",
        listOf(
            CoachNotes.WorkoutNote("i1", "6'x4 repeats", "Rep 1: 320 W\nRep 2: 322 W", listOf("Reps on target", "HR settled"),
                "Good work.\n\n- keep targets\n- add 5 W later\n\nSee you Thursday."),
            CoachNotes.WorkoutNote("i2", "3x10' SubT", "Rep 1: 300 W", listOf("Slightly low"), null),
        ),
        listOf(
            CoachNotes.Qa(1, "2026-01-05 19:40", "6'x4 repeats", "Raise targets?", "Reps on target; HR settled", "Not yet.\nHold one more week."),
            CoachNotes.Qa(2, "2026-01-05 19:42", "3x10' SubT", "Too slow?", "Slightly low", null),
        ),
    )

    @Test fun coachNotesRoundTrip() {
        val n = sampleNote()
        assertEquals(n, CoachNotes.parse(CoachNotes.render(n)))
        assertEquals(CoachNotes.render(n), CoachNotes.render(CoachNotes.parse(CoachNotes.render(n))!!))
    }

    @Test fun coachNotesExactFormat() {
        val n = CoachNotes.Note("- Goal: sub-3", listOf(CoachNotes.WorkoutNote("i9", "Easy 8", "Avg 200 W", listOf("On target", "HR fine"), null)),
            listOf(CoachNotes.Qa(1, "2026-01-05 19:40", "Easy 8", "Push more?", "On target; HR fine", null)))
        val expected = "TRAINING TODAY COACH NOTES v1\n" +
            "(Written by the Training Today app. A coach fills in the lines marked (pending). Keep the === lines unchanged.)\n\n" +
            "ABOUT ME\n- Goal: sub-3\n\n" +
            "=== WORKOUT i9 | Easy 8 ===\nDATA\nAvg 200 W\nDRAFT\n- On target\n- HR fine\nRECAP\n(pending)\n\n" +
            "=== QUESTIONS ===\nQ1 | 2026-01-05 19:40 | Easy 8\nPush more?\nCONTEXT: On target; HR fine\nA1\n(pending)"
        assertEquals(expected, CoachNotes.render(n))
        assertEquals(n, CoachNotes.parse(expected))
    }

    @Test fun coachNotesWithWorkout() {
        val n = sampleNote()
        val again = CoachNotes.withWorkout(n, "new about", CoachNotes.WorkoutNote("i1", "6'x4 repeats", "other", listOf("x"), null))
        assertEquals(2, again.workouts.size)
        assertEquals(n.workouts[0], again.workouts[0])
        assertEquals("new about", again.about)
        val added = CoachNotes.withWorkout(n, "a", CoachNotes.WorkoutNote("i3", "Run", "d", listOf("l"), null))
        assertEquals(3, added.workouts.size)
        assertEquals(n.workouts[0].recap, added.workouts[0].recap)
        val fresh = CoachNotes.withWorkout(null, "me", CoachNotes.WorkoutNote("i3", "Run", "d", listOf("l"), null))
        val txt = CoachNotes.render(fresh)
        assertTrue(txt.startsWith("TRAINING TODAY COACH NOTES v1\n"))
        assertTrue(txt.contains("ABOUT ME\nme\n"))
        assertTrue(txt.endsWith("RECAP\n(pending)"))
        assertTrue(fresh.questions.isEmpty())
    }

    @Test fun coachNotesWithQuestion() {
        val n = sampleNote()
        val q = CoachNotes.withQuestion(n, "a", "2026-01-06 08:00", "Topic\nline", "first line\nsecond line\n\nthird", "x".repeat(900))
        assertEquals(3, q.questions.size)
        assertEquals(3, q.questions.last().n)
        assertEquals("first line second line third", q.questions.last().question)
        assertEquals("Topic line", q.questions.last().topic)
        assertEquals(400, q.questions.last().context.length)
        assertEquals(n.questions, q.questions.take(2))
        val first = CoachNotes.withQuestion(null, "a", "t", "tp", "q", "c")
        assertEquals(1, first.questions.single().n)
        assertEquals(q, CoachNotes.parse(CoachNotes.render(q)))
    }

    @Test fun coachNotesParseRobustness() {
        assertNull(CoachNotes.parse("Remember to stretch"))
        assertNull(CoachNotes.parse(""))
        val back = CoachNotes.parse(CoachNotes.render(sampleNote()))!!
        assertEquals("Good work.\n\n- keep targets\n- add 5 W later\n\nSee you Thursday.", back.workouts[0].recap)
        assertEquals("Not yet.\nHold one more week.", back.questions[0].answer)
        assertNull(back.workouts[1].recap)
        assertNull(back.questions[1].answer)
        assertEquals(sampleNote(), CoachNotes.parse(CoachNotes.render(sampleNote()).replace("\n", "\r\n")))
    }

    @Test fun coachNotesOnlyRunsWithTargets() {
        assertTrue(CoachNotes.eligible("Run", true))
        assertTrue(CoachNotes.eligible("VirtualRun", true))
        assertFalse(CoachNotes.eligible("Run", false))
        assertFalse(CoachNotes.eligible("Ride", true))
        assertFalse(CoachNotes.eligible("VirtualRide", true))
        assertFalse(CoachNotes.eligible("Walk", true))
    }

    @Test fun coachNotesFixtureSeeded() {
        Fixture.seed(ctx)
        val note = CoachNotes.parse(Prefs.coachNotes(ctx).values.single())!!
        assertEquals("i999", note.workouts.single().activityId)
        assertNotNull(note.workouts.single().recap)
        assertEquals(listOf(true, false), note.questions.map { it.answer != null })
        assertTrue(Prefs.coachSync(ctx))
    }

    // ================================================================ Run windows

    private val UTC: ZoneId = ZoneId.of("UTC")
    private val RW_DATE: LocalDate = LocalDate.of(2026, 6, 15)       // a Monday in summer: hot from 20 °C
    private val RW_WINTER: LocalDate = LocalDate.of(2026, 1, 15)     // winter: hot from 15 °C
    private val rwS = RwSettings()

    private fun rwT(date: LocalDate, hour: Int, min: Int = 0): Long =
        date.atStartOfDay(UTC).plusHours(hour.toLong()).plusMinutes(min.toLong()).toEpochSecond()

    private fun rwHour(
        date: LocalDate, hour: Int, temp: Double = 12.0, feels: Double? = null, dew: Double = 6.0, cloud: Double = 80.0,
        uv: Double = 0.5, rain: Double = 0.0, pct: Double = 0.0, wind: Double = 8.0, gust: Double = 12.0,
        frozen: Boolean = false, aqi: Double? = null,
    ) = Weather.Combined(
        t = rwT(date, hour), temp = temp, feels = feels ?: temp, dew = dew, cloud = cloud, uv = uv, rainMm = rain, rainPct = pct,
        wind = wind, gust = gust, aqi = aqi, frozen = frozen, agree = 5, total = 5,
    )

    private fun rwDay(f: (Int) -> Weather.Combined): List<Weather.Combined> = (0..23).map(f)
    private fun rwSun(date: LocalDate) = Weather.Sun(date, rwT(date, 6), rwT(date, 20))
    private fun rwRun(type: Weather.RunType, min: Int = 40) = Weather.PlannedRun("run", min, type, planned = true)
    private fun rwPick(date: LocalDate, hours: List<Weather.Combined>, run: Weather.PlannedRun, s: RwSettings = rwS) =
        Weather.pick(hours, date, run, listOf(rwSun(date)), s, null, UTC)
    private fun rwPlan(date: LocalDate, all: List<Weather.Combined>, rb: List<Weather.Combined> = emptyList(), run: Weather.PlannedRun = rwRun(Weather.RunType.EASY)) =
        Weather.plan(date, all, rb, listOf(rwSun(date)), run, rwS, null, UTC)
    private fun rwCls(
        temp: Double, feels: Double? = null, dew: Double = 8.0, cloud: Double = 80.0, uv: Double = 0.5, rain: Double = 0.0,
        night: Boolean = false, date: LocalDate = RW_DATE, s: RwSettings = rwS,
    ) = Weather.classify(rwHour(date, 12, temp = temp, feels = feels, dew = dew, cloud = cloud, uv = uv, rain = rain), s, date.monthValue, night)

    // ---- parsers (field shapes from the spec)

    /** A real Rainbow response (trimmed): hours sit under timelines.hourly with startTimestamp / startTimeIso. */
    @Test fun rwParseRainbowRealShape() {
        val json = """{"timelines": {"hourly": [{"startTimestamp": 1795640400, "startTimeIso": "2026-11-25T16:00:00-05:00", "precipitationChance": 0.2, "temperature": 7.98, "temperatureDewPoint": -2.21, "feelsLikeTemperature": 2.22, "precipitationType": "no_precipitation", "precipitationAmount": 0.0, "precipitationRate": 0.0, "windSpeed": 4.96, "windGust": 9.8, "windDirection": 56, "visibility": 24128, "uvIndex": 0, "humidity": 48, "pressure": 1036.67, "condition": "Cloudy"}, {"startTimestamp": 1795644000, "startTimeIso": "2026-11-25T17:00:00-05:00", "precipitationChance": 3.1, "temperature": 7.95, "temperatureDewPoint": -2.68, "feelsLikeTemperature": 2.18, "precipitationType": "no_precipitation", "precipitationAmount": 0.0, "precipitationRate": 0.0, "windSpeed": 4.88, "windGust": 11.06, "windDirection": 56, "visibility": 24128, "uvIndex": 0, "humidity": 47, "pressure": 1036.67, "condition": "Cloudy"}, {"startTimestamp": 1795647600, "startTimeIso": "2026-11-25T18:00:00-05:00", "precipitationChance": 6.0, "temperature": 8.08, "temperatureDewPoint": -1.28, "feelsLikeTemperature": 2.34, "precipitationType": "no_precipitation", "precipitationAmount": 0.0, "precipitationRate": 0.0, "windSpeed": 5.31, "windGust": 11.78, "windDirection": 57, "visibility": 24128, "uvIndex": 0, "humidity": 51, "pressure": 1036.24, "condition": "MostlyCloudy"}], "daily": [{"startTimestamp": 1795604400, "startTimeIso": "2026-11-25T06:00:00-05:00", "endTimestamp": 1795690800, "endTimeIso": "2026-11-26T06:00:00-05:00", "precipitationChance": 90.5, "temperatureMin": 3.43, "temperatureMax": 9.53, "uvIndexMax": 2, "windSpeedMax": 10.18, "windDirectionAvg": 62, "precipitationType": "rain", "precipitationAmount": 1.31, "condition": "Rain"}]}, "location": {"lat": 1.0, "lon": 2.0}, "units": {"temperature": "celsius", "feelsLikeTemperature": "celsius", "temperatureDewPoint": "celsius", "precipitationAmount": "millimeters", "precipitationRate": "millimeters_per_hour", "precipitationChance": "percent", "windSpeed": "meter_per_second", "windGust": "meter_per_second", "windDirection": "degree", "visibility": "meter", "uvIndex": "index", "humidity": "percent", "pressure": "hectopascal"}, "generatedAtTimestamp": 1795642333, "generatedAtTimeIso": "2026-11-25T21:32:13+00:00"}"""
        val h = Weather.parseRainbow(json)
        assertEquals(3, h.size)
        assertEquals(1795640400L, h[0].t)
        assertEquals(7.98, h[0].temp!!, 1e-9)
        assertEquals(95.0, h[0].cloud!!, 1e-9)           // Cloudy
        assertFalse(Weather.isFrozen(h[0].precipType))   // "no_precipitation"
    }

    @Test fun rwSeasonalHours() {
        val z = java.time.ZoneId.of("America/New_York")
        fun at(d: LocalDate, h: Int, m: Int = 0) = d.atTime(h, m).atZone(z).toEpochSecond()
        // Winter: sunset 16:37, so daylight ends ~17:07; a 100-min run may still start at 18:30 (ends 20:10 → capped 20:00)
        val w = LocalDate.of(2026, 11, 27)
        val wSun = Weather.Sun(w, at(w, 6, 58), at(w, 16, 37))
        val (wLo, wHi) = Weather.allowedRange(w, wSun, RwSettings(), z, 60 * 60L)
        assertEquals(at(w, 6, 28), wLo)                     // mornings unchanged: sunrise − 30 min
        assertEquals(at(w, 19, 30), wHi)                    // 18:30 start + 60 min
        assertEquals(at(w, 20, 0), Weather.allowedRange(w, wSun, RwSettings(), z, 3 * 3600L).second)
        assertEquals(at(w, 20, 0), Weather.nightEnd(w, z))
        // Summer: sunrise 05:35 → starts allowed from 05:00
        val su = LocalDate.of(2026, 7, 10)
        val sSun = Weather.Sun(su, at(su, 5, 35), at(su, 20, 30))
        assertEquals(at(su, 5, 0), Weather.allowedRange(su, sSun, RwSettings(), z).first)
        // Autumn (October): unchanged daylight ± 30 min
        val o = LocalDate.of(2026, 10, 10)
        val oSun = Weather.Sun(o, at(o, 7, 10), at(o, 18, 30))
        assertEquals(at(o, 6, 40) to at(o, 19, 0), Weather.allowedRange(o, oSun, RwSettings(), z, 60 * 60L))
    }

    @Test fun homeOrder() {
        assertEquals(HomeOrder.DEFAULT, HomeOrder.merge(emptyList()))
        val o = HomeOrder.move(HomeOrder.DEFAULT, "window", -2)
        assertEquals(listOf("tomorrow", "verdict", "habits", "window", "today", "power"), o.take(6))
        assertEquals(o, HomeOrder.move(o, "tomorrow", -1))           // can't move above the top
        // A saved order from before a card existed gets that card back in its default place
        val merged = HomeOrder.merge(listOf("window", "verdict"))
        assertEquals(HomeOrder.DEFAULT.size, merged.size)
        assertEquals(listOf("tomorrow", "window"), merged.take(2))   // the new card goes to its own place at the top; yours keep their order
    }

    @Test fun rwParseCoords() {
        fun ok(s: String, lat: Double, lon: Double) {
            val c = Weather.parseCoords(s); assertNotNull(s, c)
            assertEquals(s, lat, c!!.first, 1e-3); assertEquals(s, lon, c.second, 1e-3)
        }
        ok("39.95, -75.20", 39.95, -75.20)
        ok("39.9532° N, 75.1972° W", 39.9532, -75.1972)
        ok("39.9532N 75.1972W", 39.9532, -75.1972)
        ok("N 39.95 W 75.20", 39.95, -75.20)
        ok("75.1972° W, 39.9532° N", 39.9532, -75.1972)
        ok("39°57'11\"N 75°11'50\"W", 39.9531, -75.1972)
        ok("-33.87 151.21", -33.87, 151.21)
        assertNull(Weather.parseCoords("Town A"))
        assertNull(Weather.parseCoords("New York 10001"))
        assertNull(Weather.parseCoords("95, 200"))
    }

    @Test fun rwParseRainbow() {
        val json = """{"hourly":[
            {"time":"2026-06-15T14:00:00Z","temperature":18.5,"feelsLikeTemperature":18.0,"temperatureDewPoint":9.0,"uvIndex":5.2,
             "precipitationChance":40,"precipitationAmount":0.3,"precipitationRate":0.3,"precipitationType":"rain",
             "windSpeed":5.0,"windGust":9.0,"visibility":10000,"humidity":55,"condition":"PartlyCloudy"},
            {"time":"2026-06-15T15:00:00Z","temperature":19.0,"condition":"Breezy"}]}"""
        val h = Weather.parseRainbow(json)
        assertEquals(2, h.size)
        assertEquals(Instant.parse("2026-06-15T14:00:00Z").epochSecond, h[0].t)
        assertEquals(18.5, h[0].temp!!, 1e-9)
        assertEquals(18.0, h[0].wind!!, 1e-9)        // 5 m/s → km/h
        assertEquals(32.4, h[0].gust!!, 1e-9)
        assertEquals(50.0, h[0].cloud!!, 1e-9)       // PartlyCloudy → 50 %
        assertEquals(5.2, h[0].uv!!, 1e-9)
        assertEquals(0.3, h[0].rainMm!!, 1e-9)
        assertEquals(40.0, h[0].rainPct!!, 1e-9)
        assertNull("Breezy says nothing about cloud", h[1].cloud)
        assertEquals(95.0, Weather.condCloud("Drizzle")!!, 1e-9)
        assertEquals(5.0, Weather.condCloud("Clear")!!, 1e-9)
        assertEquals(25.0, Weather.condCloud("MostlyClear")!!, 1e-9)
        assertEquals(75.0, Weather.condCloud("MostlyCloudy")!!, 1e-9)
        assertTrue(Weather.parseRainbow("not json").isEmpty())
    }

    @Test fun rwParseOpenMeteoModelsAndLocalTimes() {
        // Denver in summer: UTC−6, so 08:00 local is 14:00 UTC. HRRR has nothing here (all null).
        val json = """{"utc_offset_seconds":-21600,"hourly":{"time":["2026-06-15T08:00","2026-06-15T09:00"],
            "temperature_2m_ecmwf_ifs025":[10.0,12.0],"cloud_cover_ecmwf_ifs025":[20,30],"uv_index_ecmwf_ifs025":[1.0,3.0],
            "temperature_2m_ncep_hrrr_conus":[null,null],"cloud_cover_ncep_hrrr_conus":[null,null],
            "temperature_2m_gfs_seamless":[11.0,13.0],"cloud_cover_gfs_seamless":[60,70],"weather_code_gfs_seamless":[3,73]},
            "daily":{"time":["2026-06-15"],"sunrise":["2026-06-15T05:30"],"sunset":["2026-06-15T20:30"]}}"""
        val om = Weather.parseOpenMeteo(json)!!
        assertEquals(setOf("ecmwf", "gfs"), om.models.keys)
        assertEquals(Instant.parse("2026-06-15T14:00:00Z").epochSecond, om.models.getValue("ecmwf")[0].t)
        assertEquals(3.0, om.models.getValue("ecmwf")[1].uv!!, 1e-9)
        assertEquals("snow", om.models.getValue("gfs")[1].precipType)
        assertEquals(Instant.parse("2026-06-15T11:30:00Z").epochSecond, om.sun[0].rise)
        assertEquals(Instant.parse("2026-06-16T02:30:00Z").epochSecond, om.sun[0].set)
        assertNull(Weather.parseOpenMeteo("{}"))
    }

    @Test fun rwParseNwsAndNowcastAndAqi() {
        val grid = """{"properties":{"skyCover":{"values":[
            {"validTime":"2026-06-15T14:00:00+00:00/PT3H","value":80},{"validTime":"2026-06-15T17:00:00+00:00/PT1H","value":20}]}}}"""
        val h = Weather.parseNws(grid)
        assertEquals(4, h.size)
        assertEquals(listOf(80.0, 80.0, 80.0, 20.0), h.map { it.cloud })
        assertEquals(Instant.parse("2026-06-15T17:00:00Z").epochSecond, h[3].t)
        assertEquals("https://api.weather.gov/gridpoints/BOU/62,61",
            Weather.parseNwsGridUrl("""{"properties":{"forecastGridData":"https://api.weather.gov/gridpoints/BOU/62,61"}}"""))
        assertEquals(3, Weather.isoHours("PT3H")); assertEquals(26, Weather.isoHours("P1DT2H")); assertEquals(1, Weather.isoHours("PT30M"))

        val now = Weather.parseNowcast("""{"forecast":[
            {"precipRate":0.0,"precipType":"rain","timestampBegin":1781532000,"timestampEnd":1781532060},
            {"precipRate":1.5,"precipType":"snow","timestampBegin":1781532060,"timestampEnd":1781532120}],"summary":{"intensity":"light"}}""")
        assertEquals(2, now.size)
        assertEquals(1.5, now[1].rate, 1e-9)
        assertEquals(1781532120L, now[1].end)

        val aqi = Weather.parseAqi("""{"utc_offset_seconds":0,"hourly":{"time":["2026-06-15T12:00","2026-06-15T13:00"],"us_aqi":[40,120]}}""")
        assertEquals(120.0, aqi.getValue(Instant.parse("2026-06-15T13:00:00Z").epochSecond), 1e-9)
    }

    // ---- combining

    @Test fun rwCombineMedianRainbowUvAndAgreement() {
        val t = rwT(RW_DATE, 12)
        val src = mapOf(
            "rainbow" to listOf(Weather.Hour(t, temp = 10.0, feels = 9.0, dew = 5.0, cloud = 50.0, uv = 1.0, rainMm = 0.0, wind = 10.0)),
            "ecmwf" to listOf(Weather.Hour(t, temp = 12.0, feels = 12.0, dew = 7.0, cloud = 20.0, uv = 3.0, rainMm = 0.0, wind = 14.0)),
            "gfs" to listOf(Weather.Hour(t, temp = 20.0, feels = 20.0, dew = 9.0, cloud = 10.0, uv = 2.0, rainMm = 0.0, wind = 18.0)),
            "nws" to listOf(Weather.Hour(t, cloud = 90.0)),
            "nbm" to listOf(Weather.Hour(t, cloud = 80.0)),
            "hrrr" to listOf(Weather.Hour(t, cloud = 70.0)),
        )
        val c = Weather.combine(src).single()
        assertEquals("median of 10, 12, 20", 12.0, c.temp!!, 1e-9)
        assertEquals("median of 9, 12, 20", 12.0, c.feels!!, 1e-9)
        assertEquals("median dew point", 7.0, c.dew!!, 1e-9)
        assertEquals("median wind", 14.0, c.wind!!, 1e-9)
        assertEquals("UV is Rainbow's own when it has the hour", 1.0, c.uv, 1e-9)
        assertEquals("Rainbow counts double: 10, 20, 50×2, 70, 80, 90", 50.0, c.cloud!!, 1e-9)
        assertEquals(6, c.total)
        assertEquals("3 cloudy, 3 clear → 3 agree with a clear median", 3, c.agree)
    }

    // ---- observed "now"
    private fun obsHours(t0: Long): List<Weather.Combined> {
        val src = mapOf("a" to (0..4).map { Weather.Hour(t0 + it * 3600L, temp = 15.0, cloud = 36.0, uv = 1.0, rainMm = 0.0) })
        return Weather.combine(src)
    }

    @Test fun observationOverridesCurrentHourAndBlends() {
        val t0 = 1_700_000_000L - Math.floorMod(1_700_000_000L, 3600L)
        val now = t0 + 600
        val out = Weather.applyObs(obsHours(t0), listOf(Weather.Obs("tile", 90.0, now - 60)), now)
        assertEquals(90.0, out[0].cloud!!, 1e-9)
        assertEquals("70% observed + 30% forecast", 0.7 * 90 + 0.3 * 36, out[1].cloud!!, 1e-9)
        assertEquals("40/60", 0.4 * 90 + 0.6 * 36, out[2].cloud!!, 1e-9)
        assertEquals("forecast only from +3 h", 36.0, out[3].cloud!!, 1e-9)
        assertEquals("observed", "satellite", out[0].obsSrc)
        assertNull(out[3].obsSrc)
    }

    @Test fun staleObservationIsIgnored() {
        val t0 = 1_700_000_000L - Math.floorMod(1_700_000_000L, 3600L)
        val now = t0 + 600
        val hrs = obsHours(t0)
        assertSame(hrs, Weather.applyObs(hrs, listOf(Weather.Obs("tile", 90.0, now - 91 * 60)), now))
        assertNotNull(Weather.pickObs(listOf(Weather.Obs("tile", 90.0, now - 89 * 60)), now))
    }

    @Test fun userTapBeatsSatelliteForFifteenMinutes() {
        val now = 1_700_000_000L
        val sat = Weather.Obs("tile", 90.0, now - 300)
        val st = Weather.Obs("station", 70.0, now - 600)
        assertEquals("station + satellite average", 80.0, Weather.pickObs(listOf(sat, st), now)!!.cloud, 1e-9)
        assertEquals("station alone when the tile is missing", 70.0, Weather.pickObs(listOf(st), now)!!.cloud, 1e-9)
        val tap = Weather.Obs("user", 10.0, now - 600)
        assertEquals("your tap wins", 10.0, Weather.pickObs(listOf(sat, st, tap), now)!!.cloud, 1e-9)
        assertEquals("after 15 min the tap lapses to satellite/station", 80.0, Weather.pickObs(listOf(sat, st, tap), now + 400)!!.cloud, 1e-9)
        assertNull("tap alone lapses to the forecast", Weather.pickObs(listOf(tap), now + 400))
    }

    @Test fun nwsCloudLayerMapping() {
        assertEquals(0.0, Weather.nwsCloudPct(listOf("CLR"))!!, 1e-9)
        assertEquals(0.0, Weather.nwsCloudPct(listOf("SKC"))!!, 1e-9)
        assertEquals(20.0, Weather.nwsCloudPct(listOf("FEW"))!!, 1e-9)
        assertEquals(40.0, Weather.nwsCloudPct(listOf("SCT"))!!, 1e-9)
        assertEquals(75.0, Weather.nwsCloudPct(listOf("FEW", "BKN"))!!, 1e-9)
        assertEquals("max layer", 100.0, Weather.nwsCloudPct(listOf("SCT", "OVC", "FEW"))!!, 1e-9)
        assertNull(Weather.nwsCloudPct(emptyList()))
        val json = """{"properties":{"timestamp":"2026-11-28T18:53:00+00:00","cloudLayers":[{"amount":"SCT"},{"amount":"BKN"}]}}"""
        val o = Weather.parseNwsObs(json)!!
        assertEquals(75.0, o.first, 1e-9)
        assertEquals(Weather.parseInstant("2026-11-28T18:53:00Z"), o.second)
    }

    @Test fun rwCombineTrustsRainbowMore() {
        val t = rwT(RW_DATE, 12)
        val two = mapOf(
            "rainbow" to listOf(Weather.Hour(t, temp = 10.0, cloud = 90.0, rainMm = 0.4)),
            "nws" to listOf(Weather.Hour(t, cloud = 20.0, rainMm = 0.0)),
        )
        val c = Weather.combine(two).single()
        assertEquals("Rainbow weighs 2 against 1", 90.0, c.cloud!!, 1e-9)
        assertEquals(0.4, c.rainMm, 1e-9)
        // learned accuracy multiplies it, and the best source gets a further boost
        assertEquals("a more accurate NWS outweighs Rainbow", 20.0, Weather.combine(two, weights = mapOf("rainbow" to 1.0, "nws" to 3.0)).single().cloud!!, 1e-9)
        assertEquals("a more accurate Rainbow wins again", 90.0, Weather.combine(two, weights = mapOf("rainbow" to 3.0, "nws" to 1.0)).single().cloud!!, 1e-9)
        // three plain sources still outvote Rainbow
        val three = two + mapOf("gfs" to listOf(Weather.Hour(t, temp = 11.0, cloud = 20.0, rainMm = 0.0)), "ecmwf" to listOf(Weather.Hour(t, temp = 11.0, cloud = 30.0, rainMm = 0.0)))
        assertEquals("20, 20, 30 against Rainbow's 90 × 2", 30.0, Weather.combine(three).single().cloud!!, 1e-9)
        assertEquals(0.0, Weather.combine(three).single().rainMm, 1e-9)
    }

    @Test fun rwCombineUvIsRainbowsElseMedianOfOthers() {
        val t = rwT(RW_DATE, 12)
        val others = mapOf(
            "ecmwf" to listOf(Weather.Hour(t, temp = 12.0, cloud = 50.0, uv = 3.0)),
            "gfs" to listOf(Weather.Hour(t, temp = 12.0, cloud = 50.0, uv = 2.0)),
            "nbm" to listOf(Weather.Hour(t, temp = 12.0, cloud = 50.0, uv = 0.5)),
        )
        assertEquals("median of the others, not the maximum", 2.0, Weather.combine(others).single().uv, 1e-9)
        val withRb = others + ("rainbow" to listOf(Weather.Hour(t, temp = 12.0, cloud = 50.0, uv = 0.4)))
        assertEquals("Rainbow's UV", 0.4, Weather.combine(withRb).single().uv, 1e-9)
        val rbNoUv = others + ("rainbow" to listOf(Weather.Hour(t, temp = 12.0, cloud = 50.0)))
        assertEquals("Rainbow has no UV that hour: the others' median", 2.0, Weather.combine(rbNoUv).single().uv, 1e-9)
    }

    /** A winter day where Rainbow sees [rbCloud] / [rbRain] and the other three sources [otherCloud] / [otherRain]. */
    private fun rwDisagreeDay(rbCloud: Double, otherCloud: Double, rbRain: Double = 0.0, otherRain: Double = 0.0): Weather.DayPlan {
        val d = RW_WINTER
        fun hr(h: Int, c: Double, r: Double) = Weather.Hour(rwT(d, h), temp = 9.0, feels = 9.0, dew = 5.0, cloud = c, uv = 0.3, rainMm = r, wind = 8.0)
        val src = mapOf(
            "rainbow" to (0..23).map { hr(it, rbCloud, rbRain) },
            "ecmwf" to (0..23).map { hr(it, otherCloud, otherRain) },
            "gfs" to (0..23).map { hr(it, otherCloud, otherRain) },
            "nbm" to (0..23).map { hr(it, otherCloud, otherRain) },
        )
        return Weather.plan(d, Weather.combine(src), emptyList(), listOf(rwWinSun(d)), rwRun(Weather.RunType.EASY, 60), rwS, null, UTC)
    }

    @Test fun rwRainbowDisagreementNote() {
        val cloudy = rwDisagreeDay(rbCloud = 90.0, otherCloud = 20.0)
        assertTrue(cloudy.windows.isNotEmpty())
        assertEquals("Rainbow: cloudy · others: clearing — trusting Rainbow", cloudy.summary.note)
        assertTrue(cloudy.summary.lines().contains(cloudy.summary.note!!))
        assertEquals("Rainbow: clearing · others: cloudy — trusting Rainbow", rwDisagreeDay(rbCloud = 20.0, otherCloud = 90.0).summary.note)
        assertEquals("Rainbow: rain · others: dry — trusting Rainbow", rwDisagreeDay(rbCloud = 90.0, otherCloud = 90.0, rbRain = 0.4).summary.note)
        assertEquals("Rainbow: dry · others: rain — trusting Rainbow", rwDisagreeDay(rbCloud = 90.0, otherCloud = 90.0, otherRain = 0.4).summary.note)
        assertNull("no note when they agree", rwDisagreeDay(rbCloud = 90.0, otherCloud = 85.0).summary.note)
        assertNull("both on the same side of 60%", rwDisagreeDay(rbCloud = 30.0, otherCloud = 10.0).summary.note)
    }

    @Test fun rwDayTitles() {
        val today = LocalDate.of(2026, 11, 27)
        assertEquals("Today", RwText.dayTitle(today, today, java.util.Locale.ENGLISH))
        assertEquals("Tomorrow · Sat 28", RwText.dayTitle(today.plusDays(1), today, java.util.Locale.ENGLISH))
        assertEquals("Mon 30 Nov", RwText.dayTitle(LocalDate.of(2026, 11, 30), today, java.util.Locale.ENGLISH))
    }

    @Test fun rwHourListRowsAndLabels() {
        assertEquals("Cloudy", RwHourList.condLabel(90.0, 0.0)); assertEquals("Mostly cloudy", RwHourList.condLabel(60.0, 0.0))
        assertEquals("Partly cloudy", RwHourList.condLabel(30.0, 0.0)); assertEquals("Clear", RwHourList.condLabel(5.0, 0.0))
        assertEquals("Rain", RwHourList.condLabel(90.0, 1.0)); assertEquals("Drizzle", RwHourList.condLabel(90.0, 0.3))
        val d = RW_WINTER
        val p = rwWinPlan(d, rwDay { h -> rwHour(d, h, temp = 9.0, cloud = 95.0, uv = 0.3, dew = if (h in 8..10) 3.0 else 9.0) }, rwRun(Weather.RunType.SUBT, 60), rwWinSun(d))
        val rows = RwHourList.rows(p, rwS, UTC)
        assertTrue(rows.isNotEmpty())
        val r8 = rows.first { it.hour.t == rwT(d, 8) }
        assertTrue("best stretch hour: bright bar", r8.best && r8.inWindow && r8.bar == 0xFF5CFFA8.toInt())
        assertEquals(0xFF3DD68C.toInt(), r8.uvColor)
        val r7 = rows.first { it.hour.t == rwT(d, 7) }
        assertTrue("window but not best", r7.inWindow && !r7.best && r7.bar == 0xFF2FA36B.toInt())
        assertTrue(rows.first { it.hour.t == rwT(d, 3) || it.hour.t == rwT(d, 4) || it.hour.t == rwT(d, 5) }.night)
        val seps = RwHourList.separators(p, rwT(d, 7), UTC).map { it.first }
        assertTrue(seps.toString(), seps.contains("🌅 06:59 Sunrise"))
        assertTrue(RwHourList.separators(p, rwT(d, 17), UTC).any { it.first == "🌇 16:37 Sunset" })
        assertEquals("● Now 08:20", RwHourList.nowMarker(rwT(d, 8), rwT(d, 8, 20), UTC))
        assertNull(RwHourList.nowMarker(rwT(d, 8), rwT(d, 9, 20), UTC)); assertNull(RwHourList.nowMarker(rwT(d, 8), null, UTC))
    }

    // ---- the UV rule

    @Test fun rwUvRule() {
        val d = RW_DATE
        fun why(uv: Double, cloud: Double, t: Weather.RunType) = Weather.notRunnableReason(rwHour(d, 12, uv = uv, cloud = cloud), t, rwS, d.monthValue)
        for (t in Weather.RunType.values()) {
            assertNull("0.5 is fine under a clear sky ($t)", why(0.5, 0.0, t))
            assertNull("0.6 is the edge ($t)", why(0.6, 5.0, t))
            assertNotNull("1.5 under 70% cloud is not ($t)", why(1.5, 70.0, t))
            assertNull("1.5 under 80% cloud is ($t)", why(1.5, 80.0, t))
            assertNull("2.0 under 75% cloud is ($t)", why(2.0, 75.0, t))
            assertNotNull("2.2 is never ($t)", why(2.2, 100.0, t))
        }
        assertTrue(why(1.5, 70.0, Weather.RunType.EASY)!!.contains("75%"))
        assertTrue(why(2.2, 100.0, Weather.RunType.EASY)!!.contains("over your limit"))
        assertNull("a long run no longer has limit − 1", why(1.5, 80.0, Weather.RunType.LONG))
        assertEquals(Weather.Grade.NO, Weather.gradeHour(rwHour(d, 12, uv = 1.5, cloud = 70.0), Weather.RunType.EASY, rwS, d.monthValue))
        assertEquals(Weather.Grade.GOOD, Weather.gradeHour(rwHour(d, 12, uv = 1.5, cloud = 80.0), Weather.RunType.EASY, rwS, d.monthValue))
        // the three settings
        val loose = RwSettings(uvFree = 1.0, uvCloud = 50.0, uvLimit = 3.0)
        assertNull(Weather.notRunnableReason(rwHour(d, 12, uv = 2.5, cloud = 55.0), Weather.RunType.EASY, loose, d.monthValue))
        assertNotNull(Weather.notRunnableReason(rwHour(d, 12, uv = 3.5, cloud = 100.0), Weather.RunType.EASY, loose, d.monthValue))
        // a day of UV 1.5 under 70% cloud has no window; under 80% the whole day does
        val dim = rwDay { h -> rwHour(RW_WINTER, h, temp = 8.0, cloud = 70.0, uv = 1.5) }
        assertTrue(rwWinPlan(RW_WINTER, dim, rwRun(Weather.RunType.EASY, 60), rwWinSun(RW_WINTER)).windows.isEmpty())
        val dull = rwDay { h -> rwHour(RW_WINTER, h, temp = 8.0, cloud = 80.0, uv = 1.5) }
        assertTrue(rwWinPlan(RW_WINTER, dull, rwRun(Weather.RunType.EASY, 60), rwWinSun(RW_WINTER)).windows.isNotEmpty())
    }

    @Test fun rwUvDotColours() {
        assertEquals(0xFF3DD68C.toInt(), RwChart.uvColor(0.5, 10.0, rwS))
        assertEquals("1.5 under 60% cloud: yellow", 0xFFFFC53D.toInt(), RwChart.uvColor(1.5, 60.0, rwS))
        assertEquals("1.5 under 80% cloud: green", 0xFF3DD68C.toInt(), RwChart.uvColor(1.5, 80.0, rwS))
        assertEquals("over 2: red", 0xFFFF6B6B.toInt(), RwChart.uvColor(2.5, 95.0, rwS))
    }

    // ---- the best stretch grows while it stays cloudy and low-UV

    private fun rwStretchDay(cloudy: IntRange) = rwDay { h -> rwHour(RW_WINTER, h, temp = 9.0, cloud = if (h in cloudy) 95.0 else 60.0, uv = 0.3, dew = 5.0) }
    private fun rwStretchPlan(cloudy: IntRange, type: Weather.RunType, min: Int) =
        rwWinPlan(RW_WINTER, rwStretchDay(cloudy), rwRun(type, min), rwWinSun(RW_WINTER))

    @Test fun rwBestStretchStopsWhenTheCloudDrops() {
        val d = RW_WINTER
        for ((type, min) in listOf(Weather.RunType.EASY to 60, Weather.RunType.LONG to 90, Weather.RunType.SUBT to 60, Weather.RunType.TT to 40)) {
            val b = rwStretchPlan(8..9, type, min).best!!
            assertTrue("$type: no growth past the cloud: ${Weather.range(b, UTC)}", b.end <= rwT(d, 10))
            assertTrue("$type: it reaches the end of the cloud: ${Weather.range(b, UTC)}", b.end == rwT(d, 10) || type == Weather.RunType.TT)
        }
        val easy = rwStretchPlan(8..9, Weather.RunType.EASY, 60).best!!
        assertEquals(rwT(d, 8), easy.start); assertEquals(rwT(d, 10), easy.end)
        val long = rwStretchPlan(8..9, Weather.RunType.LONG, 90).best!!
        assertEquals(rwT(d, 8), long.start); assertEquals(rwT(d, 10), long.end)
    }

    @Test fun rwBestStretchIsCappedAtRunPlusTwoHours() {
        val d = RW_WINTER
        for ((type, min) in listOf(Weather.RunType.EASY to 60, Weather.RunType.LONG to 90, Weather.RunType.SUBT to 60, Weather.RunType.TT to 40)) {
            val b = rwStretchPlan(8..14, type, min).best!!
            val len = b.end - b.start
            assertTrue("$type: ${len / 60} min is at most the run + 2 h", len <= min * 60L + 7200L)
            assertTrue("$type: it grew past the seed (${len / 60} min)", len > ((min + 30) * 60L + 1799L) / 1800L * 1800L)
        }
        val easy = rwStretchPlan(8..14, Weather.RunType.EASY, 60).best!!
        assertEquals("exactly run + 2 h", 3 * 3600L, easy.end - easy.start)
        assertEquals(rwT(d, 8), easy.start)
    }

    @Test fun rwBestStretchNeedsOptimalSlots() {
        // cloud 70 % is fine to run in but not optimal: the stretch stays at its seed length
        val hours = rwDay { h -> rwHour(RW_WINTER, h, temp = 9.0, cloud = if (h in 8..9) 95.0 else 60.0, uv = 0.3, rain = if (h == 10) 0.3 else 0.0) }
        val b = rwWinPlan(RW_WINTER, hours, rwRun(Weather.RunType.EASY, 60), rwWinSun(RW_WINTER)).best!!
        assertEquals(rwT(RW_WINTER, 10), b.end)
        // a dew point more than 2 °C above the seed's stops a SubT stretch, however cloudy
        val dew = rwDay { h -> rwHour(RW_WINTER, h, temp = 9.0, cloud = 95.0, uv = 0.3, dew = if (h in 8..9) 3.0 else 9.0) }
        val sb = rwWinPlan(RW_WINTER, dew, rwRun(Weather.RunType.SUBT, 60), rwWinSun(RW_WINTER)).best!!
        assertEquals(rwT(RW_WINTER, 8), sb.start); assertEquals(rwT(RW_WINTER, 10), sb.end)
        // best stretch text for easy / long and the tag
        val ep = rwStretchPlan(8..9, Weather.RunType.EASY, 60)
        val line = RwText.bestLine(ep.best, ep.run, ep.hours, UTC)!!
        assertEquals("Best 08:00–10:00 · ☁️ 95%, UV 0.3", line)
        assertEquals("best 08:00–10:00", RwText.bestTag(ep.best, ep.run, ep.hours, UTC))
    }

    @Test fun rwCombineDissentAndRainChance() {
        val t = rwT(RW_DATE, 12)
        val src = mapOf(
            "rainbow" to listOf(Weather.Hour(t, temp = 10.0, cloud = 90.0, rainMm = 0.0, rainPct = 10.0)),
            "ecmwf" to listOf(Weather.Hour(t, temp = 10.0, cloud = 10.0, rainMm = 0.0, rainPct = 55.0)),
            "gfs" to listOf(Weather.Hour(t, temp = 10.0, cloud = 90.0, rainMm = 0.0, rainPct = 20.0)),
            "nws" to listOf(Weather.Hour(t, cloud = 85.0)),
            "nbm" to listOf(Weather.Hour(t, cloud = 90.0)),
            "hrrr" to listOf(Weather.Hour(t, cloud = 90.0)),
        )
        val c = Weather.combine(src).single()
        assertEquals(5, c.agree); assertEquals(6, c.total)
        assertEquals(listOf("ecmwf" to "clear"), c.dissent)
        assertEquals("rain chance is the maximum", 55.0, c.rainPct, 1e-9)
        assertEquals("rain amount is the median", 0.0, c.rainMm, 1e-9)
    }

    @Test fun rwNowcastOverridesRain() {
        val t = rwT(RW_DATE, 12)
        val dry = mapOf("rainbow" to listOf(Weather.Hour(t, temp = 10.0, cloud = 90.0, rainMm = 0.0)), "gfs" to listOf(Weather.Hour(t, temp = 11.0, cloud = 90.0, rainMm = 0.0)))
        // the whole hour at 2 mm/h
        val wet = (0 until 60).map { Weather.NowStep(t + it * 60L, t + it * 60L + 60, 2.0, "rain") }
        assertEquals(2.0, Weather.combine(dry, wet).single().rainMm, 1e-9)
        // half the hour at 4 mm/h, half dry: mean of the 10-minute maxima
        val half = (0 until 60).map { Weather.NowStep(t + it * 60L, t + it * 60L + 60, if (it < 30) 4.0 else 0.0, "rain") }
        assertEquals(2.0, Weather.combine(dry, half).single().rainMm, 1e-9)
        // only 20 minutes of nowcast covers the hour: ignored, the sources' median stays
        val short = (0 until 20).map { Weather.NowStep(t + it * 60L, t + it * 60L + 60, 5.0, "rain") }
        assertEquals(0.0, Weather.combine(dry, short).single().rainMm, 1e-9)
        // the 10-minute step keeps its maximum
        val spike = (0 until 60).map { Weather.NowStep(t + it * 60L, t + it * 60L + 60, if (it == 5) 6.0 else 0.0, "rain") }
        assertEquals(1.0, Weather.combine(dry, spike).single().rainMm, 1e-9)
    }

    @Test fun rwIceAfterRainAndFrozenType() {
        val t = rwT(RW_DATE, 12)
        val src = mapOf("gfs" to listOf(
            Weather.Hour(t - 3600, temp = 1.0, cloud = 90.0, rainMm = 1.0),
            Weather.Hour(t, temp = -2.0, cloud = 90.0, rainMm = 0.0),
            Weather.Hour(t + 3600, temp = 6.0, cloud = 90.0, rainMm = 0.0),
        ))
        val c = Weather.combine(src)
        assertFalse(c[0].icy)
        assertTrue("at or below 0 °C within 12 h of rain", c[1].icy)
        assertFalse(c[2].icy)
        assertTrue(Weather.dangerous(c[1]))
        assertTrue(Weather.combine(mapOf("rainbow" to listOf(Weather.Hour(t, temp = 0.5, cloud = 90.0, rainMm = 1.0, precipType = "snow")))).single().frozen)
    }

    // ---- classification and colour

    @Test fun rwEffectiveTemperature() {
        assertEquals("feels-like below 5", 3.0, Weather.effTemp(8.0, 3.0)!!, 1e-9)
        assertEquals("feels-like above 25", 27.0, Weather.effTemp(24.0, 27.0)!!, 1e-9)
        assertEquals("air temperature in between", 15.0, Weather.effTemp(15.0, 12.0)!!, 1e-9)
        assertEquals(15.0, Weather.effTemp(15.0, null)!!, 1e-9)
        assertEquals(Weather.Band.COLD, rwCls(temp = 8.0, feels = 3.0).band)
        assertEquals(Weather.Band.COOL, rwCls(temp = 8.0).band)
        val hot26 = rwS.copy(hotSummer = 26.0)
        assertEquals("feels-like 27 is hot", Weather.Band.HOT, rwCls(temp = 24.0, feels = 27.0, s = hot26).band)
        assertEquals(Weather.Band.WARM, rwCls(temp = 24.0, feels = 24.0, s = hot26).band)
    }

    @Test fun rwHotThresholdDependsOnMonth() {
        assertEquals(Weather.Band.HOT, rwCls(temp = 16.0, date = RW_WINTER).band)
        assertEquals(Weather.Band.WARM, rwCls(temp = 16.0, date = RW_DATE).band)
        assertEquals(Weather.Band.HOT, rwCls(temp = 20.0, date = RW_DATE).band)
        assertEquals(Weather.Band.COLD, rwCls(temp = 4.9).band)
        assertEquals(Weather.Band.COOL, rwCls(temp = 5.0).band)
        assertEquals(Weather.Band.WARM, rwCls(temp = 14.0).band)
    }

    @Test fun rwColourTable() {
        assertEquals("hot, sunny and humid", Weather.Tone.DEEP, rwCls(temp = 28.0, dew = 18.0, cloud = 20.0, uv = 7.0).tone)
        assertEquals("hot and sunny", Weather.Tone.DRED, rwCls(temp = 28.0, dew = 10.0, cloud = 20.0, uv = 7.0).tone)
        assertEquals("hot and humid with rain", Weather.Tone.RED, rwCls(temp = 26.0, dew = 18.0, cloud = 90.0, uv = 1.0, rain = 1.0).tone)
        assertEquals("hot, humid, cloudy", Weather.Tone.ORR, rwCls(temp = 26.0, dew = 18.0, cloud = 90.0, uv = 1.0).tone)
        assertEquals("warm and sunny", Weather.Tone.ORR, rwCls(temp = 17.0, cloud = 20.0, uv = 5.0).tone)
        assertEquals("warm, humid, cloudy", Weather.Tone.OR, rwCls(temp = 17.0, dew = 17.0, cloud = 90.0, uv = 1.0).tone)
        assertEquals("warm, cloudy, low UV", Weather.Tone.LO2, rwCls(temp = 17.0, dew = 8.0, cloud = 90.0, uv = 1.0).tone)
        assertEquals("cool, sunny and humid", Weather.Tone.LO2, rwCls(temp = 10.0, dew = 17.0, cloud = 20.0, uv = 4.0).tone)
        assertEquals("cool, cloudy, low UV", Weather.Tone.BEST, rwCls(temp = 10.0, cloud = 90.0, uv = 0.5).tone)
        assertEquals("cold and cloudy", Weather.Tone.CHILL, rwCls(temp = 2.0, cloud = 90.0, uv = 0.3).tone)
        assertEquals("below 0 °C with UV 0–1", Weather.Tone.CHILL, rwCls(temp = -4.0, cloud = 30.0, uv = 0.8).tone)
        assertEquals("cold and sunny", Weather.Tone.LO1, rwCls(temp = 2.0, cloud = 20.0, uv = 3.0).tone)
        assertEquals("night hours are drawn dark", Weather.Tone.NIGHT, rwCls(temp = 10.0, night = true).tone)
        assertEquals(0xFF7FB59A.toInt(), Weather.Tone.BEST.argb); assertEquals(0xFFA3241C.toInt(), Weather.Tone.DEEP.argb); assertEquals(0xFF2A303D.toInt(), Weather.Tone.NIGHT.argb)
    }

    @Test fun rwHourFlagsAndIcons() {
        val h = rwHour(RW_DATE, 12, uv = 4.0, cloud = 20.0, rain = 0.8, aqi = 120.0, gust = 40.0)
        val c = Weather.classify(h, rwS, 6, false)
        assertTrue(c.sunny); assertTrue(c.wet)
        val easy = Weather.icons(h, c, Weather.RunType.EASY, rwS)
        assertTrue("💧" in easy && "😷" in easy && "☀" in easy)
        assertFalse("gust icon only on TT days", "💨" in easy)
        assertTrue("💨" in Weather.icons(h, c, Weather.RunType.TT, rwS))
        assertFalse("AQI 120 is a caution, not dangerous", Weather.dangerous(h))
        assertTrue(Weather.dangerous(rwHour(RW_DATE, 12, aqi = 160.0)))
        assertTrue(rwCls(temp = 10.0, cloud = 90.0).cloudy)
        // light rain counts as dry
        assertFalse(rwCls(temp = 10.0, rain = 0.3).wet)
    }

    // ---- window picks per run type

    @Test fun rwTtPicksCoolestAbove5() {
        val d = RW_DATE
        val hours = rwDay { h -> when (h) {
            in 0..8 -> rwHour(d, h, temp = 3.0, uv = 0.5, dew = 4.0)
            in 9..11 -> rwHour(d, h, temp = 8.0, uv = 1.5, dew = 4.0)
            else -> rwHour(d, h, temp = 16.0 + (h - 12), uv = 3.5, cloud = 40.0, dew = 8.0)
        } }
        val w = rwPick(d, hours, rwRun(Weather.RunType.TT, 40)).best!!
        assertTrue("never below 5 °C: ${w.minTemp}", w.minTemp!! >= 5.0)
        assertTrue("in the 8 °C stretch, starting ${(w.start - rwT(d, 0)) / 60} min in", w.start >= rwT(d, 9) && w.start <= rwT(d, 11))
    }

    @Test fun rwTtMayBreakUvLimitThenCap() {
        val d = RW_DATE
        // 5 °C all day but sunny: TT accepts the UV and asks for a cap
        val hours = rwDay { h -> rwHour(d, h, temp = 8.0, cloud = 20.0, uv = 5.0, dew = 3.0) }
        val w = rwPick(d, hours, rwRun(Weather.RunType.TT, 40)).best!!
        assertTrue("🧢" in w.icons)
        assertTrue(w.warnings.any { it.contains("cap") })
    }

    @Test fun rwLongAvoidsColdAndUvButAcceptsHeat() {
        val d = RW_DATE
        val hours = rwDay { h -> when (h) {
            in 6..8 -> rwHour(d, h, temp = 6.0, feels = 3.0, uv = 0.3, cloud = 90.0)
            in 9..12 -> rwHour(d, h, temp = 12.0, uv = 0.5, cloud = 70.0)
            in 13..19 -> rwHour(d, h, temp = 29.0, uv = 6.0, cloud = 20.0, dew = 12.0)
            else -> rwHour(d, h, temp = 12.0, uv = 0.5, cloud = 80.0)
        } }
        val w = rwPick(d, hours, rwRun(Weather.RunType.LONG, 90)).best!!
        assertTrue("feels no colder than 5 °C: ${w.minFeels}", w.minFeels!! >= 5.0)
        assertTrue("UV within the rule: ${w.maxUv}", w.maxUv <= 0.6)
        assertTrue(w.start >= rwT(d, 9) && w.end <= rwT(d, 13))

        val hot = rwDay { h -> rwHour(d, h, temp = 28.0, uv = 0.5, cloud = 95.0, dew = 10.0) }
        val long = rwPick(d, hot, rwRun(Weather.RunType.LONG, 90)).best!!
        val easy = rwPick(d, hot, rwRun(Weather.RunType.EASY, 90)).best!!
        val subt = rwPick(d, hot, rwRun(Weather.RunType.SUBT, 90)).best!!
        assertTrue("heat costs a long run nothing: ${long.score}", long.score < 3.0)
        assertTrue("heat costs an easy run nothing: ${easy.score}", easy.score < 3.0)
        assertTrue("but SubT feels it: ${subt.score}", subt.score > long.score + 10)
        assertFalse(long.dangerous)
    }

    @Test fun rwEasyAcceptsHeatTtDoesNot() {
        val d = RW_DATE
        // hot, cloudy, low-UV morning vs a cooler but sunny midday
        val hours = rwDay { h ->
            if (h in 11..19) rwHour(d, h, temp = 15.0, uv = 3.0, cloud = 10.0, dew = 8.0)
            else rwHour(d, h, temp = 24.0, uv = 0.8, cloud = 90.0, dew = 14.0)
        }
        val easy = rwPick(d, hours, rwRun(Weather.RunType.EASY, 40)).best!!
        val tt = rwPick(d, hours, rwRun(Weather.RunType.TT, 40)).best!!
        assertTrue("easy takes the hot, cloudy morning", easy.end <= rwT(d, 11, 30))
        assertTrue("TT wants the cooler midday", tt.start >= rwT(d, 11))
    }

    @Test fun rwHeavyRainAllDayAndIce() {
        val d = RW_DATE
        val rain = rwDay { h -> rwHour(d, h, temp = 10.0, cloud = 100.0, uv = 0.0, rain = 3.0, pct = 90.0) }
        val pk = rwPick(d, rain, rwRun(Weather.RunType.EASY))
        val w = pk.best!!
        assertTrue(w.wet); assertFalse(pk.risky)
        assertTrue("💧" in w.icons)
        assertTrue(w.warnings.any { it.contains("gym or outside") })
        assertTrue(rwPlan(d, rain).summary.suggestion.startsWith("Gym or outside"))

        val ice = rwDay { h -> rwHour(d, h, temp = -2.0, cloud = 100.0, uv = 0.0, rain = 1.0, frozen = true) }
        val ik = rwPick(d, ice, rwRun(Weather.RunType.EASY))
        assertTrue("every window has a dangerous hour", ik.risky)
        assertTrue(ik.best!!.dangerous)
        assertTrue("⛔" in ik.best!!.icons)
        assertTrue(ik.best!!.warnings.any { it.startsWith("⛔") && it.contains("gym recommended") })
        val plan = rwPlan(d, ice)
        assertTrue(plan.risky)
        assertTrue(plan.summary.suggestion.contains("Gym recommended"))
        assertTrue("risky shows in the shift signature", "risky" in Weather.sigOf(plan)!!.warns)
        assertTrue("rain shows in the shift signature", "rain" in Weather.sigOf(rwPlan(d, rain))!!.warns)
    }

    @Test fun rwNarrowWindowWarns() {
        val d = RW_DATE
        // only 07:00-08:00 is dry; a 30 min run + 30 min buffer needs exactly that hour
        val hours = rwDay { h -> if (h == 7) rwHour(d, h, rain = 0.0) else rwHour(d, h, rain = 3.0, pct = 90.0) }
        val w = rwPick(d, hours, rwRun(Weather.RunType.EASY, 30)).best!!
        assertEquals(rwT(d, 7), w.start)
        assertTrue(w.narrow)
        assertTrue("⚠" in w.icons)
        // a wide dry stretch is not narrow
        val wide = rwDay { h -> rwHour(d, h, rain = 0.0) }
        assertFalse(rwPick(d, wide, rwRun(Weather.RunType.EASY, 30)).best!!.narrow)
    }

    @Test fun rwNightWindowOnlyWhenNothingFitsInDaylight() {
        val d = RW_DATE
        val hours = rwDay { h -> rwHour(d, h) }
        // 16 h of running (930 min + 30 min buffer): nothing fits between sunrise − 30 min and sunset + 30 min (15 h)
        val w = rwPick(d, hours, rwRun(Weather.RunType.EASY, 930)).best
        assertNotNull(w)
        assertTrue(w!!.night); assertTrue("🌙" in w.icons)
        assertFalse(rwPick(d, hours, rwRun(Weather.RunType.EASY, 40)).best!!.night)
    }

    @Test fun rwRainbowPickDiffersFromOverall() {
        val d = RW_DATE
        val all = rwDay { h -> if (h < 10) rwHour(d, h, rain = 0.0) else rwHour(d, h, rain = 3.0, pct = 90.0) }
        val rb = rwDay { h -> if (h < 10) rwHour(d, h, rain = 3.0, pct = 90.0) else rwHour(d, h, rain = 0.0) }
        val p = rwPlan(d, all, rb)
        assertNotNull(p.window); assertNotNull(p.rainbow)
        assertFalse("different windows", p.same)
        assertTrue(p.window!!.end <= rwT(d, 10, 30))
        assertTrue(p.rainbow!!.start >= rwT(d, 10))
        assertNotNull(p.summary.rainbow)
        assertTrue(p.summary.rainbow!!.startsWith("Rainbow prefers "))

        val same = rwPlan(d, all, all)
        assertTrue(same.same)
        assertNull(same.summary.rainbow)
        assertTrue(same.summary.agree!!.contains("✓"))

        val noRainbow = rwPlan(d, all)
        assertFalse(noRainbow.rainbowPresent)
        assertTrue(noRainbow.summary.agree!!.contains("Rainbow isn't connected"))
    }

    @Test fun rwWindowOverlapRule() {
        val d = RW_DATE
        fun win(a: Long, b: Long) = rwPick(d, rwDay { rwHour(d, it) }, rwRun(Weather.RunType.EASY, 40)).best!!.copy(start = a, end = b)
        val a = win(rwT(d, 7), rwT(d, 8, 30))
        assertEquals(1.0, Weather.overlap(a, a), 1e-9)
        assertTrue(Weather.overlap(a, win(rwT(d, 7, 30), rwT(d, 9))) < 0.8)
        assertTrue(Weather.overlap(a, win(rwT(d, 7, 15), rwT(d, 8, 45))) >= 0.8)
        assertEquals(0.0, Weather.overlap(a, win(rwT(d, 12), rwT(d, 13, 30))), 1e-9)
    }

    @Test fun rwSummaryHasTheDayShapeAndOneSuggestion() {
        val d = RW_DATE
        val hours = rwDay { h -> rwHour(d, h, temp = 9.0 + h / 3.0, cloud = 80.0, uv = if (h in 11..15) 4.0 else 0.5, rain = if (h in 16..18) 1.0 else 0.0) }
        val p = rwPlan(d, hours)
        val lines = p.summary.lines()
        assertTrue(lines[0], lines[0].contains("°F (") && lines[0].contains("°C)") && lines[0].contains("rain 16:00–19:00") && lines[0].contains("UV up to 4"))
        assertTrue(lines.any { it.startsWith("Windows: ") || it.startsWith("You can run") })
        assertTrue(p.summary.suggestion.startsWith("Run any time") || p.summary.suggestion.startsWith("Go at") || p.summary.suggestion.startsWith("Gym"))
        assertNotNull("the temperature line is there", p.summary.temp)
        assertTrue(p.summary.short.isNotBlank())
        assertFalse(rwPlan(d, emptyList()).let { !it.noData })
    }

    // ---- v3: whole windows

    private fun rwWinSun(d: LocalDate) = Weather.Sun(d, rwT(d, 6, 59), rwT(d, 16, 37))
    private fun rwWinPlan(d: LocalDate, hours: List<Weather.Combined>, run: Weather.PlannedRun, sun: Weather.Sun = rwSun(d), second: Weather.PlannedRun? = null) =
        Weather.plan(d, hours, emptyList(), listOf(sun), run, rwS, null, UTC, second)

    @Test fun rwHourGrading() {
        val d = RW_DATE
        fun why(h: Weather.Combined, t: Weather.RunType) = Weather.notRunnableReason(h, t, rwS, d.monthValue)
        assertNull("UV 1.5 under 80% cloud", why(rwHour(d, 12, uv = 1.5), Weather.RunType.EASY))
        assertNull("long runs have the same UV rule", why(rwHour(d, 12, uv = 1.5), Weather.RunType.LONG))
        assertNotNull("UV 1.5 under 50% cloud", why(rwHour(d, 12, uv = 1.5, cloud = 50.0), Weather.RunType.EASY))
        assertNotNull("UV over the limit", why(rwHour(d, 12, uv = 2.5), Weather.RunType.EASY))
        assertNotNull("rain over 0.5 mm/h", why(rwHour(d, 12, rain = 0.8), Weather.RunType.EASY))
        assertNull("light rain is fine", why(rwHour(d, 12, rain = 0.4), Weather.RunType.EASY))
        assertEquals(Weather.Grade.OK, Weather.gradeHour(rwHour(d, 12, rain = 0.4), Weather.RunType.EASY, rwS, d.monthValue))
        assertEquals(Weather.Grade.GOOD, Weather.gradeHour(rwHour(d, 12), Weather.RunType.EASY, rwS, d.monthValue))
        assertNotNull("ice", why(rwHour(d, 12, frozen = true), Weather.RunType.EASY))
        assertNotNull("bad air", why(rwHour(d, 12, aqi = 160.0), Weather.RunType.EASY))
        assertNotNull("too hot for SubT", why(rwHour(d, 12, temp = 22.0), Weather.RunType.SUBT))
        assertNotNull("too hot for TT", why(rwHour(d, 12, temp = 22.0), Weather.RunType.TT))
        assertNull("heat is welcome on an easy run", why(rwHour(d, 12, temp = 22.0), Weather.RunType.EASY))
    }

    @Test fun rwBigWinterDayIsOneWindow() {
        val d = RW_WINTER
        val hours = rwDay { h -> if (h < 15) rwHour(d, h, temp = 8.0, cloud = 90.0, uv = 0.3) else rwHour(d, h, temp = 8.0, rain = 2.0, pct = 90.0) }
        val p = rwWinPlan(d, hours, rwRun(Weather.RunType.EASY, 60), rwWinSun(d))
        assertEquals(1, p.windows.size)
        assertEquals(rwT(d, 7), p.windows[0].start); assertEquals(rwT(d, 15), p.windows[0].end)
        assertFalse("8 h is not tight", p.windows[0].narrow)
        assertEquals(p.windows[0], p.window)
        assertNotNull("easy runs get a best stretch too", p.best)
        assertEquals("Run any time 07:00–15:00", RwText.headline(p, UTC).text)
        assertFalse(RwText.headline(p, UTC).tight)
        assertNotNull(p.summary.temp)
        assertTrue("the old single-window summary line is gone", p.summary.lines().none { it.contains("Why:") })
    }

    @Test fun rwSummerTwoTightWindows() {
        val d = RW_DATE
        val hours = rwDay { h -> rwHour(d, h, temp = 15.0, uv = if (h in 7..17) 5.0 else 0.5) }
        val p = rwWinPlan(d, hours, rwRun(Weather.RunType.SUBT, 90))
        assertEquals(2, p.windows.size)
        assertEquals(rwT(d, 5), p.windows[0].start); assertEquals(rwT(d, 7), p.windows[0].end)
        assertEquals(rwT(d, 18), p.windows[1].start); assertEquals(rwT(d, 20, 30), p.windows[1].end)
        assertTrue(p.windows.all { it.narrow })
        val head = RwText.headline(p, UTC)
        assertTrue(head.tight); assertEquals("Tight: 05:00–07:00 ⚠", head.text)
        assertEquals("next 18:00–20:30", RwText.nextText(p, UTC))
        assertNull("too tight for a best stretch", p.best)
        assertNotNull(p.why[rwT(d, 9)])
    }

    @Test fun rwRainCutsTheWindow() {
        val d = RW_DATE
        val hours = rwDay { h -> if (h < 12) rwHour(d, h) else rwHour(d, h, rain = 2.0, pct = 90.0) }
        val w = rwWinPlan(d, hours, rwRun(Weather.RunType.EASY, 60)).windows.single()
        assertEquals(rwT(d, 5), w.start); assertEquals(rwT(d, 12), w.end)
        // a run longer than the dry stretch leaves no window at all (and the old least-bad pick stays)
        val none = rwWinPlan(d, hours.map { if (it.t < rwT(d, 7)) it.copy(rainMm = 2.0) else if (it.t >= rwT(d, 8)) it.copy(rainMm = 2.0) else it }, rwRun(Weather.RunType.EASY, 90))
        assertTrue(none.windows.isEmpty()); assertNotNull(none.window)
        assertTrue(RwText.headline(none, UTC).none)
    }

    @Test fun rwBestStretchForEveryRunType() {
        val d = RW_WINTER
        val hours = rwDay { h -> rwHour(d, h, temp = 9.0, cloud = 95.0, uv = 0.3, dew = if (h in 8..10) 3.0 else 9.0) }
        val subt = rwWinPlan(d, hours, rwRun(Weather.RunType.SUBT, 60), rwWinSun(d))
        val b = subt.best!!
        assertTrue("best sits in the low dew-point hours: ${Weather.range(b, UTC)}", b.start >= rwT(d, 8) && b.end <= rwT(d, 11))
        assertTrue(b.start >= subt.windows[0].start && b.end <= subt.windows[0].end)
        assertTrue(RwText.bestLine(b, subt.run, subt.hours, UTC)!!.startsWith("Best for SubT 08:00–11:00 · dew 37°F (3°C)"))
        assertNotNull("easy gets one", rwWinPlan(d, hours, rwRun(Weather.RunType.EASY, 60), rwWinSun(d)).best)
        assertNotNull("long gets one", rwWinPlan(d, hours, rwRun(Weather.RunType.LONG, 90), rwWinSun(d)).best)
        assertNotNull("TT gets one too", rwWinPlan(d, hours, rwRun(Weather.RunType.TT, 40), rwWinSun(d)).best)
    }

    @Test fun rwWinterWindowsStartAtSevenUnlessOnlyEarlierWorks() {
        val d = RW_WINTER
        val run = rwRun(Weather.RunType.EASY, 60)
        val allDry = rwDay { rwHour(d, it) }
        assertEquals("06:00 is dry but 07:00 on is fine too", rwT(d, 7), rwWinPlan(d, allDry, run).windows.first().start)
        val earlyOnly = rwDay { h -> if (h in 5..7) rwHour(d, h) else rwHour(d, h, rain = 2.0, pct = 90.0) }
        val w = rwWinPlan(d, earlyOnly, run).windows.single()
        assertEquals("only early is dry: start early", rwT(d, 5, 30), w.start)
        assertEquals(rwT(d, 8), w.end)
        // summer is not trimmed
        assertEquals(rwT(RW_DATE, 5), rwWinPlan(RW_DATE, rwDay { rwHour(RW_DATE, it) }, run).windows.first().start)
    }

    @Test fun rwTwoRunsPlacement() {
        val d = RW_DATE
        val main = rwRun(Weather.RunType.EASY, 60)
        val dbl = Weather.PlannedRun("double", 35, Weather.RunType.EASY, planned = true, load = 24.0)
        // one big window reaching past 16:00: ② goes in it
        val dry = rwWinPlan(d, rwDay { rwHour(d, it) }, main, second = dbl)
        assertEquals(rwT(d, 16), dry.secondWindow!!.start); assertNull(dry.bikeSwap)
        val lines = RwText.twoRunLines(dry, UTC)!!
        assertTrue(lines.first.startsWith("① run")); assertTrue(lines.hi.startsWith("after 16:00 → 16:00–20:30")); assertFalse(lines.bad)
        // a separate late window
        val split = rwWinPlan(d, rwDay { h -> if (h in 12..16) rwHour(d, h, rain = 2.0, pct = 90.0) else rwHour(d, h) }, main, second = dbl)
        assertEquals(2, split.windows.size)
        assertEquals(rwT(d, 17), split.secondWindow!!.start)
        assertNull(split.bikeSwap)
        // nothing after 16:00: the indoor ride, load-equivalent
        val none = rwWinPlan(d, rwDay { h -> if (h >= 12) rwHour(d, h, rain = 3.0, pct = 90.0) else rwHour(d, h) }, main, second = dbl)
        assertNull(none.secondWindow)
        val bike = none.bikeSwap!!
        assertEquals(45, bike.minutes); assertEquals(24, bike.load); assertEquals(35, bike.runMinutes)
        assertTrue(RwText.bikeLine(bike).startsWith("45′ easy ride · 55–65% FTP · ≈ same load")); assertTrue(RwText.bikeLine(bike).contains("(≈ 24)"))
        assertEquals("- 45m 55-65%", RwText.bikeDescription(bike).lines().first())
        assertTrue(RwText.twoRunLines(none, UTC)!!.bad)
        // without a stored load, an easy run's load per minute is used
        assertEquals(45, Weather.bikeSwapFor(Weather.PlannedRun("double", 35, Weather.RunType.EASY, planned = true)).minutes)
        assertEquals(20, Weather.bikeSwapFor(Weather.PlannedRun("strides", 10, Weather.RunType.EASY, planned = true, load = 3.0)).minutes)
        // no second run: nothing extra
        assertNull(rwWinPlan(d, rwDay { rwHour(d, it) }, main).secondWindow)
    }

    @Test fun rwSecondRunFromTheWeek() {
        val ds = RW_DATE.toString()
        fun wk(name: String, sec: Int, st: WorkoutStatus = WorkoutStatus.PLANNED, load: Int = 30) = Workout(name, "Run", sec, load, 0.0, st, ds)
        val week = listOf(wk("60m Easy", 3600), wk("35' double", 2100, load = 24))
        assertEquals("60m Easy", Weather.runOf(week, ds).name)
        val second = Weather.secondOf(week, ds)!!
        assertEquals(35, second.minutes); assertEquals(24.0, second.load!!, 1e-9)
        assertNull("one run: no second", Weather.secondOf(listOf(wk("60m Easy", 3600)), ds))
        assertNull("the first is done: no second", Weather.secondOf(listOf(wk("60m Easy", 3600, WorkoutStatus.DONE), wk("35' double", 2100)), ds))
    }

    @Test fun rwTemperatureLinePercentile() {
        val d = RW_WINTER
        val feels = mapOf(7 to 2.0, 8 to 3.0, 9 to 4.0, 10 to 5.0, 11 to 6.0, 12 to 5.0, 13 to 4.0, 14 to 3.0)
        val hours = rwDay { h -> rwHour(d, h, temp = 8.0, feels = feels[h] ?: 5.0) }
        val base = rwPick(d, hours, rwRun(Weather.RunType.EASY)).best!!
        val warm = Weather.tempLine(hours, base.copy(start = rwT(d, 10), end = rwT(d, 12)), rwT(d, 7), rwT(d, 15), rwS)
        assertEquals("Day feels 36–43°F (2–6°C) 🧤 · you're in the warmest 13%", warm)
        val cool = Weather.tempLine(hours, base.copy(start = rwT(d, 7), end = rwT(d, 9)), rwT(d, 7), rwT(d, 15), rwS)!!
        assertTrue(cool, cool.endsWith("you're in the coolest 13%"))
        assertEquals(1, Regex("🧤").findAll(warm!!).count())
        val mild = Weather.tempLine(rwDay { rwHour(d, it, temp = 10.0, feels = 10.0) }, base, rwT(d, 7), rwT(d, 15), rwS)!!
        assertFalse("no glove when it isn't cold", mild.contains("🧤"))
        assertTrue(mild, mild.startsWith("Day feels 50°F (10°C)"))
    }

    @Test fun rwWindowChangeRules() {
        val d = RW_DATE
        fun w(a: Int, b: Int, am: Int = 0, bm: Int = 0) = rwT(d, a, am) to rwT(d, b, bm)
        val base = listOf(w(7, 15))
        assertNull("unchanged", RwText.windowChange(base, base, UTC))
        assertNull("20 minutes is not a change", RwText.windowChange(base, listOf(w(7, 14, 0, 40)), UTC))
        val shrink = RwText.windowChange(base, listOf(w(7, 12)), UTC)!!
        assertEquals("Window changed: now 07:00–12:00", shrink.title)
        assertTrue(shrink.body, shrink.body.contains("ends earlier") && shrink.body.contains("was 07:00–15:00"))
        assertNotNull("grows by 30 minutes", RwText.windowChange(base, listOf(rwT(d, 6, 30) to rwT(d, 15)), UTC))
        assertTrue("grows at the end", RwText.windowChange(base, listOf(w(7, 16)), UTC)!!.body.contains("lasts longer"))
        assertTrue("split in two", RwText.windowChange(base, listOf(w(7, 11), w(13, 15)), UTC)!!.body.contains("split"))
        val closed = RwText.windowChange(base, emptyList(), UTC)!!
        assertEquals("Run window closed", closed.title)
        assertEquals("New run window: 17:00–18:30", RwText.windowChange(emptyList(), listOf(w(17, 18, 0, 30)), UTC)!!.title)
        assertNull(RwText.windowChange(emptyList(), emptyList(), UTC))
        assertEquals(base, RwText.decode(RwText.encode(base)))
        assertEquals(emptyList<Pair<Long, Long>>(), RwText.decode(RwText.encode(emptyList())))
        assertNull(RwText.decode(null))
    }

    @Test fun rwNoAlertsInsideAWindowThenOneMissedNotice() {
        val d = RW_DATE
        val wins = listOf(rwT(d, 7) to rwT(d, 15), rwT(d, 17, 30) to rwT(d, 18, 30))
        assertTrue("inside the morning window", RwText.insideOpen(wins, rwT(d, 9)))
        assertFalse("between windows", RwText.insideOpen(wins, rwT(d, 16)))
        assertNull("nothing while inside an open window", RwText.justClosed(wins, rwT(d, 10), planned = true, done = false))
        assertNull("window still open at 14:59", RwText.justClosed(wins, rwT(d, 14, 59), true, false))
        val closed = RwText.justClosed(wins, rwT(d, 15, 5), true, false)
        assertEquals(wins[0], closed)
        assertNull("run done: no notice", RwText.justClosed(wins, rwT(d, 15, 5), true, true))
        assertNull("not a run day", RwText.justClosed(wins, rwT(d, 15, 5), false, false))
        assertEquals("still within the 3 h after the evening window", wins[1], RwText.justClosed(wins, rwT(d, 19), true, false))
        assertNull("too long ago", RwText.justClosed(wins, rwT(d, 22), true, false))
        val note = RwText.missedNote(closed!!, wins, listOf(rwT(d.plusDays(1), 7) to rwT(d.plusDays(1), 14)), rwT(d, 15, 5), UTC)
        assertEquals("You missed today's window (07:00–15:00)", note.title)
        assertEquals("Next option: 17:30–18:30 · or tomorrow 07:00–14:00", note.body)
        val late = RwText.missedNote(wins[1], wins.take(1) + wins.drop(1), emptyList(), rwT(d, 19), UTC)
        assertTrue(late.body.contains("No more windows today"))
        // 1h30 left
        assertEquals(wins[0], RwText.leftIn(wins, rwT(d, 14, 20)))
        assertNull("two hours left is too early", RwText.leftIn(wins, rwT(d, 13, 0)))
        assertEquals(wins[0], RwText.leftIn(wins, rwT(d, 13, 30)))
        assertNull("the last few minutes are too late to bother", RwText.leftIn(wins, rwT(d, 14, 57)))
        assertNull("not inside a window", RwText.leftIn(wins, rwT(d, 16)))
    }

    @Test fun rwNotificationTexts() {
        val d = RW_WINTER
        val easy = rwWinPlan(d, rwDay { h -> if (h < 15) rwHour(d, h, temp = 8.0, cloud = 95.0, uv = 0.3) else rwHour(d, h, rain = 2.0, pct = 90.0) }, rwRun(Weather.RunType.EASY, 60), rwWinSun(d))
        val eve = RwText.dayNote(easy, rwS, UTC, today = false)
        assertEquals("Tomorrow you can run 07:00–15:00", eve.title)
        assertTrue(eve.body, eve.body.contains("UV ≤ 0.3"))
        assertEquals("Today: 07:00–15:00 · best ${RwText.range(easy.best!!, UTC)}", RwText.dayNote(easy, rwS, UTC, today = true).title)
        val subt = rwWinPlan(d, rwDay { h -> rwHour(d, h, temp = 9.0, cloud = 95.0, uv = 0.3, dew = if (h in 8..10) 3.0 else 9.0) }, rwRun(Weather.RunType.SUBT, 60), rwWinSun(d))
        val morning = RwText.dayNote(subt, rwS, UTC, today = true)
        assertEquals("Today: ${RwText.range(subt.windows[0], UTC)} · best for SubT ${RwText.range(subt.best!!, UTC)}", morning.title)
        val tight = rwWinPlan(RW_DATE, rwDay { h -> rwHour(RW_DATE, h, temp = 15.0, uv = if (h in 7..17) 5.0 else 0.5) }, rwRun(Weather.RunType.SUBT, 90))
        val tn = RwText.dayNote(tight, rwS, UTC, today = true)
        assertEquals("Tight today: only 05:00–07:00", tn.title)
        assertTrue(tn.body.startsWith("Next: 18:00–20:30"))
        val twoWins = rwWinPlan(RW_DATE, rwDay { h -> if (h in 12..16) rwHour(RW_DATE, h, rain = 2.0, pct = 90.0) else rwHour(RW_DATE, h) }, rwRun(Weather.RunType.EASY, 60))
        assertEquals("Tomorrow you can run 05:00–12:00 and 17:00–20:30", RwText.dayNote(twoWins, rwS, UTC, today = false).title)
        val dbl = Weather.PlannedRun("double", 35, Weather.RunType.EASY, planned = true, load = 24.0)
        val bike = rwWinPlan(RW_DATE, rwDay { h -> if (h >= 12) rwHour(RW_DATE, h, rain = 3.0, pct = 90.0) else rwHour(RW_DATE, h) }, rwRun(Weather.RunType.EASY, 60), second = dbl)
        assertTrue(RwText.dayNote(bike, rwS, UTC, today = false).body.contains("② no run window after 16:00: 45′ indoor ride instead?"))
        val none = rwWinPlan(RW_DATE, rwDay { rwHour(RW_DATE, it, rain = 3.0, pct = 90.0) }, rwRun(Weather.RunType.EASY, 60))
        assertEquals("Tomorrow: no run window fits", RwText.dayNote(none, rwS, UTC, today = false).title)
    }

    @Test fun rwChartDrawsAndScrubs() {
        val d = RW_WINTER
        val hours = rwDay { h -> rwHour(d, h, temp = 8.0, cloud = 90.0, uv = 0.3, dew = 4.0, rain = if (h >= 15) 2.0 else 0.0) }
        val p = rwWinPlan(d, hours, rwRun(Weather.RunType.SUBT, 60), rwWinSun(d))
        val spec = RwChart.spec(p, rwS, UTC)
        assertTrue(spec.extra)
        assertEquals(1, spec.wins.size)
        val geo = RwChart.geo(spec, 800, 2f)
        assertTrue(geo.h > 150f)
        // scrub inside the window
        val inside = RwChart.probe(spec, geo, geo.x(9.5f))!!
        assertTrue(inside.inWindow); assertNull(inside.why)
        assertEquals("09:00", inside.time(UTC))
        // outside it: the reason is rain
        val out = RwChart.probe(spec, geo, geo.x(16.5f))!!
        assertFalse(out.inWindow)
        assertTrue(out.why!!.startsWith("rain"))
        // outside the running hours
        val night = RwChart.probe(spec, geo, geo.x(spec.start + 0.5f))!!
        if (!night.inWindow) assertNotNull(night.why)
        // nowcast: 10-minute steps within 4 h of now
        val now = rwT(d, 10, 5)
        val steps = listOf(Weather.NowStep(rwT(d, 10, 20), rwT(d, 10, 30), 1.2, "rain"))
        val s2 = RwChart.spec(p, rwS, UTC, now, steps)
        val fine = RwChart.probe(s2, geo, geo.x(10.4f))!!
        assertTrue(fine.fineStep)
        assertEquals("10:20", fine.time(UTC))
        assertEquals(1.2, fine.rain, 1e-9)
        // lifted
        assertEquals(RwChart.uvColor(0.5, 50.0, rwS), 0xFF3DD68C.toInt())
        assertEquals(RwChart.uvColor(1.5, 50.0, rwS), 0xFFFFC53D.toInt())
    }


    // ================================================================ 15-minute steps

    private val M15_JSON = """{"utc_offset_seconds":0,"minutely_15":{"time":["2026-06-15T10:00","2026-06-15T10:15","2026-06-15T10:30","2026-06-15T10:45"],
        "temperature_2m_ncep_hrrr_conus":[10.0,10.5,11.0,null],"temperature_2m_ncep_nbm_conus":[12.0,12.5,null,null],
        "precipitation_ncep_hrrr_conus":[0.0,0.1,0.2,null],"wind_speed_10m_ncep_hrrr_conus":[8.0,9.0,10.0,11.0],
        "dew_point_2m_ncep_hrrr_conus":[4.0,4.0,5.0,5.0]}}"""

    @Test fun rwParseMinutely15() {
        val h = Weather.parseMinutely15(M15_JSON)
        assertEquals("the last slot has no temperature or rain: skipped", 3, h.size)
        val t0 = Instant.parse("2026-06-15T10:00:00Z").epochSecond
        assertEquals(listOf(t0, t0 + 900, t0 + 1800), h.map { it.t })
        assertEquals("median of two models", 11.0, h[0].temp!!, 1e-9)
        assertEquals(11.5, h[1].temp!!, 1e-9)
        assertEquals("one model left", 11.0, h[2].temp!!, 1e-9)
        assertEquals("mm per 15 min becomes mm/h", 0.4, h[1].rainMm!!, 1e-9)
        assertEquals(9.0, h[1].wind!!, 1e-9)
        assertEquals(4.0, h[0].dew!!, 1e-9)
        assertNull("no cloud column: the hourly one is used later", h[0].cloud)
        assertNull(h[0].uv)
        // a single model answers with plain names; the offset moves local times to UTC
        val plain = Weather.parseMinutely15("""{"utc_offset_seconds":-21600,"minutely_15":{"time":["2026-06-15T08:00","2026-06-15T08:15"],"temperature_2m":[9.0,9.5],"precipitation":[0.0,0.25],"cloud_cover":[40,50]}}""")
        assertEquals(Instant.parse("2026-06-15T14:00:00Z").epochSecond, plain[0].t)
        assertEquals(1.0, plain[1].rainMm!!, 1e-9)
        assertEquals(50.0, plain[1].cloud!!, 1e-9)
        // junk never throws
        assertTrue(Weather.parseMinutely15("{}").isEmpty())
        assertTrue(Weather.parseMinutely15("not json").isEmpty())
        assertTrue(Weather.parseMinutely15("""{"minutely_15":{"time":["2026-06-15T10:07"],"temperature_2m":[1]}}""").size == 1)
        assertTrue(Weather.parseMinutely15("""{"minutely_15":{"time":["bad"],"temperature_2m":[1]}}""").isEmpty())
        assertTrue(Weather.parseMinutely15("""{"minutely_15":{"time":[]}}""").isEmpty())
    }

    @Test fun rwMinutely15Url() {
        val u = WeatherApi.minutely15Url(40.015, -105.27, "temperature_2m,precipitation", "ncep_hrrr_conus,ncep_nbm_conus")
        assertTrue(u, u.contains("minutely_15=temperature_2m,precipitation") && u.contains("models=ncep_hrrr_conus,ncep_nbm_conus") && u.contains("forecast_days=2"))
        assertFalse(WeatherApi.minutely15Url(40.0, -105.0, "temperature_2m", null).contains("models="))
    }

    /** Hours 12 and 14 are wet by the hourly forecast (2 mm/h), but the 15-minute shape puts the rain in 12:15–12:30 and 14:45–15:00 only. */
    private fun fineDay(d: LocalDate): Pair<List<Weather.Combined>, List<Weather.Combined>> {
        val hourly = rwDay { h -> rwHour(d, h, rain = if (h == 12 || h == 14) 2.0 else 0.0, pct = if (h == 12 || h == 14) 80.0 else 0.0) }
        val slots = (0..23).flatMap { h -> (0..3).map { q ->
            val wet = (h == 12 && q == 1) || (h == 14 && q == 3)
            Weather.Hour(t = rwT(d, h, q * 15), temp = 12.0, rainMm = if (wet) 8.0 else 0.0)
        } }
        return hourly to Weather.fineCombined(slots, hourly)
    }

    @Test fun rwFineRainKeepsTheHourlyTotal() {
        val d = RW_DATE
        val (_, fine) = fineDay(d)
        assertEquals(96, fine.size)
        val wet = fine.filter { it.rainMm > 0.0 }
        assertEquals(listOf(rwT(d, 12, 15), rwT(d, 14, 45)), wet.map { it.t })
        assertEquals("the hour's 2 mm/h spread over four slots: 8 in one", 8.0, wet[0].rainMm, 1e-9)
        assertEquals("cloud comes from the hourly forecast", 80.0, fine[5].cloud!!, 1e-9)
        // the Rainbow nowcast wins where it covers a slot
        val fineNow = Weather.fineCombined(
            (0..3).map { q -> Weather.Hour(t = rwT(d, 9, q * 15), temp = 12.0, rainMm = 0.0) },
            rwDay { h -> rwHour(d, h) },
            listOf(Weather.NowStep(rwT(d, 9, 15), rwT(d, 9, 30), 1.4, "rain")),
        )
        assertEquals(listOf(0.0, 1.4, 0.0, 0.0), fineNow.map { it.rainMm })
    }

    @Test fun rwWindowEdgesFallOnQuarterHours() {
        val d = RW_DATE
        // a 30 min buffer keeps the one-hour dry gap at 13:00 too short for a 40 min run (with the 20 min default it fits)
        val rwS = rwS.copy(bufferMin = 30)
        val (hourly, fine) = fineDay(d)
        val run = rwRun(Weather.RunType.EASY, 40)
        val plain = Weather.plan(d, hourly, emptyList(), listOf(rwSun(d)), run, rwS, null, UTC)
        assertEquals("hourly only: the wet hours cut the day at :00", listOf(rwT(d, 12), rwT(d, 20, 30)), plain.windows.map { it.end })
        assertTrue(plain.windows.all { it.start % 1800 == 0L && it.end % 1800 == 0L })
        val p = Weather.plan(d, hourly, emptyList(), listOf(rwSun(d)), run, rwS, null, UTC, fine = fine)
        assertEquals(listOf(rwT(d, 12, 15), rwT(d, 14, 45), rwT(d, 20, 30)), p.windows.map { it.end })
        assertEquals("a window may start on :30", rwT(d, 12, 30), p.windows[1].start)
        assertEquals(rwT(d, 15), p.windows[2].start)
        assertEquals(96, p.fine.size)
        assertEquals("the :15 edge shows in the text", "05:00–12:15", RwText.range(p.windows[0], UTC))
        assertFalse("the window's own slots are dry", p.windows[1].wet)
        assertTrue("15-minute slots explain themselves", p.why[rwT(d, 12, 15)]!!.startsWith("rain"))
        // no 15-minute data for the day: exactly the hourly answer
        val same = Weather.plan(d, hourly, emptyList(), listOf(rwSun(d)), run, rwS, null, UTC, fine = emptyList())
        assertEquals(plain.windows.map { it.start to it.end }, same.windows.map { it.start to it.end })
        // every window still holds the run plus its buffer
        val tinyRun = rwRun(Weather.RunType.EASY, 10)
        val q = Weather.plan(d, hourly, emptyList(), listOf(rwSun(d)), tinyRun, rwS, null, UTC, fine = fine)
        assertTrue(q.windows.all { it.end - it.start >= (10 + rwS.bufferMin) * 60L })
    }

    @Test fun rwScrubStepsGoFromTenMinutesToFifteenToHours() {
        val d = RW_DATE
        val (hourly, fine) = fineDay(d)
        val p = Weather.plan(d, hourly, emptyList(), listOf(rwSun(d)), rwRun(Weather.RunType.EASY, 40), rwS, null, UTC, fine = fine)
        val now = rwT(d, 9, 5)
        val spec = RwChart.spec(p, rwS, UTC, now, listOf(Weather.NowStep(rwT(d, 9, 5), rwT(d, 13, 0), 0.0, null)))
        val g = RwChart.geo(spec, 800, 2f)
        val ten = RwChart.probe(spec, g, g.x(10.4f))!!             // 10:24, inside the 4 h of nowcast
        assertTrue(ten.fineStep); assertEquals("10:20", ten.time(UTC))
        val quarter = RwChart.probe(spec, g, g.x(14.8f))!!          // 14:48, past the nowcast, fine data
        assertEquals("14:45", quarter.time(UTC))
        assertEquals(8.0, quarter.rain, 1e-9)
        assertFalse(quarter.inWindow)
        assertTrue(quarter.why!!.startsWith("rain"))
        val hourSpec = RwChart.spec(rwWinPlan(d, hourly, rwRun(Weather.RunType.EASY, 40)), rwS, UTC)   // no 15-minute data: hour steps
        val hg = RwChart.geo(hourSpec, 800, 2f)
        val hourStep = RwChart.probe(hourSpec, hg, hg.x(15.8f))!!
        assertEquals("15:00", hourStep.time(UTC))
        assertFalse(hourStep.fineStep)
    }

    // ================================================================ heads-up: 1h30 left

    @Test fun rwHeadsUpFiresOnceAtNinetyMinutes() {
        val d = RW_DATE
        val wins = listOf(rwT(d, 7) to rwT(d, 15), rwT(d, 17, 30) to rwT(d, 19))
        assertNull("two hours left: too early", RwText.headsUp(wins, rwT(d, 13, 0), true, false))
        assertEquals("exactly 1h30 left", wins[0], RwText.headsUp(wins, rwT(d, 13, 30), true, false))
        assertEquals(wins[0], RwText.headsUp(wins, rwT(d, 14, 20), true, false))
        assertNull("run done", RwText.headsUp(wins, rwT(d, 13, 45), true, true))
        assertNull("no run planned", RwText.headsUp(wins, rwT(d, 13, 45), false, false))
        assertNull("between the windows", RwText.headsUp(wins, rwT(d, 16, 0), true, false))
        assertNull("before the window opens", RwText.headsUp(wins, rwT(d, 6, 0), true, false))
        assertNull("the last minutes are too late to bother", RwText.headsUp(wins, rwT(d, 14, 57), true, false))
        assertNull("after the window", RwText.headsUp(wins, rwT(d, 15, 30), true, false))
        assertEquals("a 90-minute window announces itself when it opens", wins[1], RwText.headsUp(wins, rwT(d, 17, 30), true, false))
        // the words
        val n = RwText.headsUpNote(wins[0], rwT(d, 13, 30), "Easy 60", UTC)
        assertEquals("1h30 left in today's window (ends 15:00)", n.title)
        assertEquals("Easy 60 still to do", n.body)
        assertEquals("40 min left in today's window (ends 15:00)", RwText.headsUpNote(wins[0], rwT(d, 14, 20), "Easy 60", UTC).title)
        assertEquals("Your run still to do", RwText.headsUpNote(wins[0], rwT(d, 14, 0), "", UTC).body)
        // once per window: the same window, or one that moved a little, is not announced again; the next window is
        val key = RwText.headsUpKey(d, wins[0])
        assertTrue(RwText.headsUpSeen(key, d, wins[0]))
        assertTrue("moved by half an hour: still the same window", RwText.headsUpSeen(key, d, rwT(d, 7, 30) to rwT(d, 15, 30)))
        assertFalse(RwText.headsUpSeen(key, d, wins[1]))
        assertFalse("another day", RwText.headsUpSeen(key, d.plusDays(1), wins[0]))
        assertFalse(RwText.headsUpSeen(null, d, wins[0]))
        assertFalse(RwText.headsUpSeen("garbage", d, wins[0]))
        // when to look next: 1h30 before a window closes (10 s past), the window's opening for a short one
        assertEquals(rwT(d, 13, 30) + 10, RwText.nextHeadsUpAt(wins, rwT(d, 9)))
        assertEquals(rwT(d, 17, 30) + 10, RwText.nextHeadsUpAt(wins, rwT(d, 14, 0)))
        assertNull(RwText.nextHeadsUpAt(wins, rwT(d, 18, 0)))
        assertNull(RwText.nextHeadsUpAt(emptyList(), rwT(d, 9)))
    }

    @Test fun rwHeadsUpNotificationIsSentOncePerWindow() {
        val d = LocalDate.now()
        val w1 = Weather.atMinutes(d, 7 * 60, UTC) to Weather.atMinutes(d, 15 * 60, UTC)
        val note = RwText.Note("1h30 left in today's window (ends 15:00)", "Easy still to do")
        Notifier.windowLeft(ctx, note, d, w1)
        val first = Prefs.lastNotified(ctx, "rw_left")
        assertEquals(RwText.headsUpKey(d, w1), first)
        Notifier.windowLeft(ctx, note, d, w1.first + 900 to w1.second + 900)     // forecast moved a little: same window
        assertEquals(first, Prefs.lastNotified(ctx, "rw_left"))
        val w2 = Weather.atMinutes(d, 17 * 60, UTC) to Weather.atMinutes(d, 19 * 60, UTC)
        Notifier.windowLeft(ctx, note, d, w2)
        assertEquals(RwText.headsUpKey(d, w2), Prefs.lastNotified(ctx, "rw_left"))
    }

    // ================================================================ the sky

    @Test fun rwSkyRandomIsSeededAndStable() {
        assertEquals("the mockup's generator", 114404.0 / 233280.0, RwChart.Rnd(7).next(), 1e-12)
        val a = RwChart.puffs(10); val b = RwChart.puffs(10)
        assertEquals(RwChart.MAX_PUFFS, a.size)
        assertEquals(a.map { it.fx }, b.map { it.fx }); assertEquals(a.map { it.fy }, b.map { it.fy }); assertEquals(a.map { it.fr }, b.map { it.fr })
        assertTrue(a.all { it.fx in 0f..1f && it.fy in 0f..1f && it.fr in 0f..1f })
        assertNotEquals("another hour looks different", a.map { it.fx }, RwChart.puffs(11).map { it.fx })
        assertEquals(RwChart.stars(22).map { it.fx }, RwChart.stars(22).map { it.fx })
        assertTrue(RwChart.stars(22).all { it.fy <= 0.7f && it.alpha in 0.4f..0.9f })
        // more cloud only adds puffs (the first ones stay)
        assertEquals(0, RwChart.puffCount(0.0)); assertEquals(5, RwChart.puffCount(50.0)); assertEquals(9, RwChart.puffCount(100.0)); assertEquals(9, RwChart.puffCount(250.0))
        // sky colour: navy at night, day blue at noon, orange glow at sunrise and sunset
        assertEquals(listOf(14, 20, 44), RwChart.skyColor(3f, 7f, 17f).toList())
        assertEquals(listOf(70, 110, 170), RwChart.skyColor(12f, 7f, 17f).toList())
        val dawn = RwChart.skyColor(7f, 7f, 17f)
        assertTrue("red leads at sunrise", dawn[0] > dawn[2] + 30 || dawn[0] > 150)
        assertEquals(RwChart.skyColor(17f, 7f, 17f).toList(), dawn.toList())
    }

    // ---- shift detection

    @Test fun rwShiftDetection() {
        val d = RW_DATE
        val a = Weather.Sig(rwT(d, 7), rwT(d, 8, 30), emptySet())
        assertNull(Weather.shiftMessage(null, a, UTC))
        assertNull("unchanged", Weather.shiftMessage(a, a, UTC))
        assertNull("20 minutes is not a shift", Weather.shiftMessage(a, a.copy(start = a.start + 1200, end = a.end + 1200), UTC))
        val moved = Weather.shiftMessage(a, Weather.Sig(rwT(d, 8), rwT(d, 9, 30), emptySet()), UTC)!!
        assertEquals("Run window shifted: forecast changed → best is 08:00–09:30 (was 07:00–08:30)", moved)
        assertNotNull("30 minutes is a shift", Weather.shiftMessage(a, a.copy(start = a.start + 1800, end = a.end + 1800), UTC))
        assertTrue(Weather.shiftMessage(a, a.copy(warns = setOf("rain")), UTC)!!.contains("rain now expected"))
        assertTrue(Weather.shiftMessage(a.copy(warns = setOf("rain")), a, UTC)!!.contains("rain has cleared"))
        assertTrue(Weather.shiftMessage(a, a.copy(warns = setOf("risky")), UTC)!!.contains("conditions now risky"))
        assertTrue(Weather.shiftMessage(a, a.copy(warns = setOf("narrow")), UTC)!!.contains("window has narrowed"))
        assertTrue(Weather.shiftMessage(a, null, UTC)!!.contains("no window fits"))
        assertEquals(a.copy(warns = setOf("narrow", "rain")), Weather.Sig.decode(a.copy(warns = setOf("rain", "narrow")).encode()))
        assertNull(Weather.Sig.decode("garbage"))
    }

    @Test fun rwQuietHoursAndStripRange() {
        assertTrue(Weather.quiet(22)); assertTrue(Weather.quiet(23)); assertTrue(Weather.quiet(0)); assertTrue(Weather.quiet(4))
        assertFalse(Weather.quiet(5)); assertFalse(Weather.quiet(12)); assertFalse(Weather.quiet(21))
        val d = RW_DATE
        // no sun times: 05:00-21:00
        val none = Weather.stripRange(d, null, rwS, UTC)
        assertEquals(rwT(d, 5), none.first); assertEquals(rwT(d, 21), none.second)
        // daylight 06:00-20:00 ± 30 min; summer mornings start at 05:00, minus 30 min margin
        val auto = Weather.stripRange(d, rwSun(d), rwS, UTC)
        assertEquals(rwT(d, 4), auto.first); assertEquals(rwT(d, 21), auto.second)
        // custom summer hours 07:00-19:00
        val custom = Weather.stripRange(d, rwSun(d), rwS.copy(auto = false, summerFrom = 7 * 60, summerTo = 19 * 60), UTC)
        assertEquals(rwT(d, 6), custom.first); assertEquals(rwT(d, 20), custom.second)
    }

    @Test fun rwStripRangeAlwaysHoldsThePickedWindows() {
        // winter, sunset 16:37, window is a night fallback 19:30-21:12
        val d = RW_WINTER
        val sun = Weather.Sun(d, rwT(d, 8), rwT(d, 16, 37))
        val hours = rwDay { h -> rwHour(d, h, rain = if (h in 6..18) 2.0 else 0.0, pct = if (h in 6..18) 80.0 else 0.0) }
        val plan = Weather.plan(d, hours, emptyList(), listOf(sun), rwRun(Weather.RunType.EASY), rwS, null, UTC)
        plan.window?.let { assertTrue(plan.lo <= it.start); assertTrue(plan.hi >= it.end) }
        val night = (plan.window ?: error("no window")).copy(start = rwT(d, 19, 30), end = rwT(d, 21, 12))
        val r = Weather.stripRange(d, sun, rwS, UTC, 2400L, listOf(night))
        assertTrue(r.second >= rwT(d, 21, 12))
        assertEquals(rwT(d, 22), r.second)
        assertTrue(r.first <= night.start)
        // a Rainbow window and a split part count too
        val early = night.copy(start = rwT(d, 5), end = rwT(d, 6))
        val r2 = Weather.stripRange(d, sun, rwS, UTC, 2400L, listOf(night, early))
        assertTrue(r2.first <= rwT(d, 4, 30)); assertTrue(r2.second >= rwT(d, 21, 12))
        // summer plans cover the 05:00 early start
        val s = Weather.stripRange(RW_DATE, rwSun(RW_DATE), rwS, UTC, 2400L)
        assertTrue(s.first <= rwT(RW_DATE, 5))
        // now - 1 h is included when it is earlier than the allowed range
        val n = Weather.stripRange(RW_DATE, rwSun(RW_DATE), rwS, UTC, 2400L, emptyList(), rwT(RW_DATE, 3, 30))
        assertTrue(n.first <= rwT(RW_DATE, 2, 30))
    }

    // ---- the planned run

    @Test fun rwPlannedRunAndType() {
        val ds = RW_DATE.toString()
        fun wk(name: String, type: String = "Run", sec: Int = 0, dist: Double = 0.0, st: WorkoutStatus = WorkoutStatus.PLANNED) = Workout(name, type, sec, 0, dist, st, ds)
        assertEquals(Weather.RunType.TT, Weather.runOf(listOf(wk("5K TT", sec = 2400)), ds).type)
        assertEquals(40, Weather.runOf(listOf(wk("5K TT", sec = 2400)), ds).minutes)
        assertEquals("a race is a TT day", Weather.RunType.TT, Weather.runOf(listOf(wk("Marathon", st = WorkoutStatus.RACE, sec = 12000)), ds).type)
        assertEquals(Weather.RunType.SUBT, Weather.runOf(listOf(wk("3x10' SubT", sec = 4200)), ds).type)
        assertEquals(Weather.RunType.LONG, Weather.runOf(listOf(wk("Long run", sec = 5400)), ds).type)
        assertEquals(Weather.RunType.EASY, Weather.runOf(listOf(wk("60m Easy", sec = 3600)), ds).type)
        assertEquals("no duration: distance at 5:30/km", 55, Weather.runOf(listOf(wk("Easy", dist = 10000.0)), ds).minutes)
        val none = Weather.runOf(listOf(wk("Easy bike", type = "Ride", sec = 3600)), ds)
        assertFalse(none.planned); assertEquals(60, none.minutes); assertEquals(Weather.RunType.EASY, none.type)
        assertEquals(60, Weather.runOf(listOf(wk("Easy")), ds).minutes)
        val done = Weather.runOf(listOf(wk("60m Easy", sec = 3600, st = WorkoutStatus.DONE)), ds)
        assertTrue(done.done)
        assertEquals("planned beats done", "Hill reps", Weather.runOf(listOf(wk("60m Easy", sec = 3600, st = WorkoutStatus.DONE), wk("Hill reps", sec = 1800)), ds).name)
    }

    // ---- storage, key security, notifications

    @Test fun rwSettingsRoundTripAndBackupLeavesKeyOut() {
        RwStore.setLocation(ctx, 40.0, -105.0, "Test place")
        RwStore.putFloat(ctx, RwStore.K_UV, 3.0)
        RwStore.putInt(ctx, RwStore.K_BUFFER, 45)
        RwStore.putBool(ctx, RwStore.K_AUTO, false)
        val s = RwStore.load(ctx)
        assertEquals(40.0, s.lat!!, 1e-9); assertEquals("Test place", s.place)
        assertEquals(3.0, s.uvLimit, 1e-9); assertEquals(45, s.bufferMin); assertFalse(s.auto)
        assertEquals("UV without cloud defaults to 0.6", 0.6, s.uvFree, 1e-9); assertEquals("cloud needed defaults to 75", 75.0, s.uvCloud, 1e-9)
        assertEquals(2.0, RwSettings().uvLimit, 1e-9)
        RwStore.putFloat(ctx, RwStore.K_UV_FREE, 0.8); RwStore.putFloat(ctx, RwStore.K_UV_CLOUD, 60.0)
        assertEquals(0.8, RwStore.load(ctx).uvFree, 1e-6); assertEquals(60.0, RwStore.load(ctx).uvCloud, 1e-9)
        assertEquals(15.0, s.hotWinter, 1e-9); assertEquals(20.0, s.hotSummer, 1e-9); assertEquals(5.0, s.cold, 1e-9); assertEquals(16.0, s.humid, 1e-9)

        // the encrypted key, cached forecasts, call counts and last-seen windows never go into a backup
        val sp = ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE)
        sp.edit().putString("rw_key_enc", "ENCRYPTED-BLOB").putString("rw_key_iv", "IV-BLOB").putString("rw_cache_om", "{\"cached\":1}")
            .putInt("rw_calls_2026-06", 12).putString("rw_sig_2026-06-15", "1|2|").apply()
        val backup = Backup.export(ctx)
        assertFalse(backup.contains("rw_key")); assertFalse(backup.contains("ENCRYPTED-BLOB"))
        assertFalse(backup.contains("rw_cache_")); assertFalse(backup.contains("rw_calls_")); assertFalse(backup.contains("rw_sig_"))
        assertTrue("settings are backed up", backup.contains("rw_uv") && backup.contains("rw_lat"))
    }

    @Test fun rwSecureKeyNeverCrashes() {
        // Robolectric has no AndroidKeyStore: saving reports false instead of throwing; with a Keystore the key round-trips
        val fake = "test-not-a-real-key"
        val saved = SecureKey.save(ctx, fake)
        if (saved) { assertEquals(fake, SecureKey.load(ctx)); assertEquals("••••-key", SecureKey.masked(ctx)) }
        else { assertFalse(SecureKey.has(ctx)); assertNull(SecureKey.load(ctx)); assertNull(SecureKey.masked(ctx)) }
        SecureKey.remove(ctx)
        assertFalse(SecureKey.has(ctx))
        assertNull(SecureKey.load(ctx))
    }

    @Test fun rwRainbowCallsAreCountedPerMonth() {
        assertEquals(0, RwStore.callsThisMonth(ctx))
        RwStore.addCall(ctx); RwStore.addCall(ctx)
        assertEquals(2, RwStore.callsThisMonth(ctx))
        assertTrue(WeatherApi.rainbowForecastUrl(40.015, -105.27).startsWith("https://api.rainbow.ai/weather/v1/forecast/-105.2700/40.0150?forecast_days=7&forecast_hours=96"))
        assertTrue(WeatherApi.rainbowNowcastUrl(40.015, -105.27).endsWith("/nowcast/v1/precip/-105.2700/40.0150"))
    }

    @Test fun rwNoLocationMeansNoFetchAndNoPlans() {
        assertFalse(RunWindows.hasLocation(ctx))
        val rep = WeatherApi.fetchAll(ctx)
        assertFalse(rep.anyOk)
        assertTrue(RunWindows.plans(ctx, LocalDate.now(), 7).isEmpty())
        assertNull(RunWindows.plan(ctx, LocalDate.now()))
        assertFalse(RunWindows.needsHourly(ctx))
    }

    @Test fun rwOfflineFetchFailsEachSourceWithoutThrowing() {
        RwStore.setLocation(ctx, 40.0, -105.0, "Test place")
        val rep = WeatherApi.fetchAll(ctx)      // Net.offline: every source fails, nothing is thrown
        assertFalse(rep.anyOk)
        assertTrue(rep.failed.isNotEmpty())
        assertEquals("no Rainbow key, so no Rainbow calls", 0, RwStore.callsThisMonth(ctx))
    }

    @Test fun rwNotificationCategories() {
        val N = NotifySettings
        for (k in listOf("rw_tomorrow", "rw_today", "rw_shift", "rw_missed", "rw_left")) assertTrue("$k on by default", N.isOn(ctx, N.cat(k)))
        assertTrue("the heads-up keeps its old key", N.cat("rw_left").label.contains("1h30"))
        N.setOn(ctx, N.cat("rw_left"), false)
        assertFalse("a choice made earlier carries over", N.isOn(ctx, N.cat("rw_left")))
        N.setOn(ctx, N.cat("rw_left"), true)
        assertEquals(20 * 60, N.time(ctx, N.cat("rw_tomorrow")))
        assertTrue("tomorrow's window wakes the app at its time", N.wakeTimes(ctx).any { it.hour == 20 && it.minute == 0 })
        N.setOn(ctx, N.cat("rw_shift"), false)
        assertFalse(N.isOn(ctx, N.cat("rw_shift")))
    }

    // ---- the whole chain on the made-up forecast

    @Test fun rwFixtureForecastMakesSevenPlans() {
        WxFixture.seed(ctx)
        val today = LocalDate.now()
        val plans = RunWindows.plans(ctx, today, 7)
        assertEquals(7, plans.size)
        for (p in plans) {
            assertFalse("${p.date} has a forecast", p.noData)
            assertNotNull("${p.date} has a window", p.window)
            assertTrue(p.rainbowPresent)
            assertTrue(p.summary.lines().isNotEmpty())
        }
        val wet = plans[2]            // fixture day 2 has heavy rain 14:00-17:59
        assertTrue("the wet afternoon is avoided: ${wet.window}", wet.window!!.maxRain <= 0.5)
        assertNull("fresh data is not labelled stale", RunWindows.asOf(ctx))
        RwStore.putCache(ctx, "om", WxFixture.omJson(), System.currentTimeMillis() - 5 * 3600_000L)
        RwStore.putCache(ctx, "rainbow", WxFixture.rainbowJson(), System.currentTimeMillis() - 5 * 3600_000L)
        RwStore.putCache(ctx, "nws", WxFixture.nwsGridJson(), System.currentTimeMillis() - 5 * 3600_000L)
        RwStore.putCache(ctx, "nowcast", WxFixture.nowcastJson(), System.currentTimeMillis() - 5 * 3600_000L)
        RwStore.putCache(ctx, "aqi", WxFixture.aqiJson(), System.currentTimeMillis() - 5 * 3600_000L)
        assertTrue(RunWindows.asOf(ctx)!!.startsWith("as of "))
        assertNotNull("old data still shows rather than blanking", RunWindows.plan(ctx, today))
    }

    @Test fun rwLeadsWithTomorrowInTheEvening() {
        val L = RunWindows.Lead.TODAY; val T = RunWindows.Lead.TOMORROW
        assertEquals("morning, window still ahead", L, RunWindows.leadDay(7, passed = false, done = false, hasWindow = true))
        assertEquals("19:59 still today", L, RunWindows.leadDay(19, passed = false, done = false, hasWindow = true))
        assertEquals("from 20:00", T, RunWindows.leadDay(20, passed = false, done = false, hasWindow = true))
        assertEquals("today's run done", T, RunWindows.leadDay(8, passed = false, done = true, hasWindow = true))
        assertEquals("window passed but not done: still today", L, RunWindows.leadDay(14, passed = true, done = false, hasWindow = true))
        assertEquals("no window, not done: still today", L, RunWindows.leadDay(9, passed = false, done = false, hasWindow = false))
        assertEquals("no single window but a split", L, RunWindows.leadDay(9, passed = false, done = false, hasWindow = false, hasSplit = true))
    }

    // ================================================================ Run windows, part 2

    // ---- location change prompt

    @Test fun locDistanceAndMoved() {
        val boulder = 40.015 to -105.27
        val denver = LocRules.distanceKm(boulder.first, boulder.second, 39.74, -104.99)
        assertTrue("Denver is about 38 km away: $denver", denver in 34.0..42.0)
        assertTrue(LocRules.moved(denver))
        val louisville = LocRules.distanceKm(boulder.first, boulder.second, 39.98, -105.13)
        assertTrue("Louisville is about 13 km away: $louisville", louisville in 10.0..16.0)
        assertFalse(LocRules.moved(louisville))
        assertEquals(0.0, LocRules.distanceKm(10.0, 20.0, 10.0, 20.0), 1e-9)
        assertEquals(111.2, LocRules.distanceKm(0.0, 0.0, 1.0, 0.0), 0.3)
        assertFalse("exactly 25 km is not moved", LocRules.moved(25.0))
        assertTrue(LocRules.moved(25.01))
        assertEquals(40.01, LocRules.round2(40.0149), 1e-9)
        assertEquals("40.01, -105.27", LocRules.latLon(40.0149, -105.2701))
    }

    @Test fun locDismissAndDue() {
        val today = LocalDate.of(2026, 11, 26)
        assertEquals(today.plusDays(1), LocRules.dismissUntil(today, 1))
        assertEquals(today.plusDays(7), LocRules.dismissUntil(today, 7))
        assertTrue(LocRules.isDismissed(today, today.plusDays(1)))
        assertFalse("on the date itself the prompt is back", LocRules.isDismissed(today, today))
        assertFalse(LocRules.isDismissed(today, null))
        val d = AskMode.DAILY; val z = AskMode.ZONE_ONLY
        assertTrue("never checked", LocRules.isDue(today, null, null, d, false))
        assertFalse("already checked today", LocRules.isDue(today, today, null, d, false))
        assertTrue("checked yesterday", LocRules.isDue(today, today.minusDays(1), null, d, false))
        assertFalse("dismissed", LocRules.isDue(today, null, today.plusDays(3), d, false))
        assertFalse("dismissed beats a zone change", LocRules.isDue(today, null, today.plusDays(3), d, true))
        assertTrue("dismissal over", LocRules.isDue(today, null, today, d, false))
        assertTrue("zone change is due at once", LocRules.isDue(today, today, null, d, true))
        assertTrue("also in zone-only mode", LocRules.isDue(today, today, null, z, true))
        assertFalse("zone-only without a change", LocRules.isDue(today, null, null, z, false))
        assertFalse("never", LocRules.isDue(today, null, null, AskMode.NEVER, true))
        assertFalse(LocRules.zoneChanged(null, "Europe/London"))
        assertFalse(LocRules.zoneChanged("Europe/London", "Europe/London"))
        assertTrue(LocRules.zoneChanged("Europe/London", "America/Denver"))
        assertEquals(AskMode.DAILY, AskMode.of(null))
        assertEquals(AskMode.NEVER, AskMode.of("never"))
    }

    @Test fun locStateStored() {
        assertEquals(AskMode.DAILY, LocState.mode(ctx))
        LocState.setMode(ctx, AskMode.ZONE_ONLY)
        assertEquals(AskMode.ZONE_ONLY, LocState.mode(ctx))
        assertNull(LocState.dismissUntil(ctx))
        LocState.setDismissUntil(ctx, LocalDate.of(2026, 12, 1))
        assertEquals(LocalDate.of(2026, 12, 1), LocState.dismissUntil(ctx))
        assertFalse("first look just records the zone", LocState.zoneChanged(ctx))
        RwStore.putStr(ctx, "rw_loc_zone", "Pacific/Auckland")
        assertTrue(LocState.zoneChanged(ctx))
        LocState.markChecked(ctx)
        assertFalse(LocState.zoneChanged(ctx))
        RwStore.setLocation(ctx, 40.0149, -105.2749, "Boulder")
        assertEquals(40.01, RwStore.load(ctx).lat!!, 1e-9)
        assertEquals(-105.27, RwStore.load(ctx).lon!!, 1e-9)
    }

    // ---- self-scoring

    @Test fun weightedMedian() {
        assertEquals(25.0, Weather.wMedian(listOf(10.0 to 1.0, 20.0 to 1.0, 30.0 to 1.0, 40.0 to 1.0))!!, 1e-9)
        assertEquals(90.0, Weather.wMedian(listOf(10.0 to 1.0, 20.0 to 2.0, 90.0 to 7.0))!!, 1e-9)
        assertEquals("exactly half the weight: midpoint", 15.0, Weather.wMedian(listOf(10.0 to 2.0, 20.0 to 1.0, 30.0 to 1.0))!!, 1e-9)
        assertEquals(7.0, Weather.wMedian(listOf(7.0 to 0.3))!!, 1e-9)
        assertNull(Weather.wMedian(emptyList()))
    }

    private fun archiveWith(n: Int = 12, hour0: Long = 1000): Scoring.Archive {
        val a = Scoring.Archive()
        for (i in 0 until n) {
            val h = hour0 + i
            a.fc[h] = hashMapOf(
                "nws" to Scoring.Call(90, -1), "gfs" to Scoring.Call(20, 0), "ecmwf" to Scoring.Call(80, 5), Scoring.ALL to Scoring.Call(85, 0),
            )
            Scoring.addObs(a, Scoring.Obs(h, 1, if (i < 4) 0 else -1, "user", h * 3600))
        }
        return a
    }

    @Test fun scoringAccuracy() {
        val a = archiveWith()
        assertEquals(100, Scoring.cloudAcc(a, "nws", 0).pct)
        assertEquals(0, Scoring.cloudAcc(a, "gfs", 0).pct)
        assertEquals(12, Scoring.cloudAcc(a, "ecmwf", 0).total)
        assertEquals("only calls with a forecast count", 0, Scoring.cloudAcc(a, "hrrr", 0).total)
        assertNull(Scoring.cloudAcc(a, "hrrr", 0).pct)
        assertEquals("observations before the window are ignored", 0, Scoring.cloudAcc(a, "nws", 5000).total)
        // wet calls: only the 4 taps that said "not raining" carry a wet answer; gfs/ecmwf/all said dry (0) / 0.05 mm (5)
        assertEquals(4, Scoring.wetAcc(a, "gfs", 0).total)
        assertEquals(100, Scoring.wetAcc(a, "gfs", 0).pct)
        assertEquals(0, Scoring.wetAcc(a, "nws", 0).total)
        val rained = Scoring.Archive(hashMapOf(7L to hashMapOf("gfs" to Scoring.Call(50, 0))), arrayListOf(Scoring.Obs(7, 1, 1, "user", 0)))
        assertEquals("forecast dry, it rained", 0, Scoring.wetAcc(rained, "gfs", 0).pct)
        // a tap and a tile reading for the same hour are separate observations; the same source replaces itself
        Scoring.addObs(a, Scoring.Obs(1000, 0, 0, "user", 1))
        assertEquals(12, a.obs.size)
        Scoring.addObs(a, Scoring.Obs(1000, 1, -1, "tile", 2))
        assertEquals(13, a.obs.size)
    }

    @Test fun scoringWeights() {
        val a = archiveWith()
        val w = Scoring.weights(Scoring.pooled(a, 0))
        assertTrue("accurate nws outweighs gfs: $w", w.getValue("nws") > w.getValue("gfs"))
        assertEquals("scaled to average 1", 1.0, w.values.average(), 1e-9)
        assertTrue(w.values.all { it > 0 })
        assertFalse("the combined pseudo-source gets no weight", Scoring.ALL in w)
        // default: equal weights until at least two sources have 10 observations
        assertTrue(Scoring.weights(Scoring.pooled(archiveWith(5), 0)).isEmpty())
        assertTrue(Scoring.weights(mapOf("nws" to Scoring.Acc(12, 12), "gfs" to Scoring.Acc(1, 3))).isEmpty())
        // a source with too few checks gets the average
        val m = Scoring.weights(mapOf("nws" to Scoring.Acc(12, 12), "gfs" to Scoring.Acc(6, 12), "hrrr" to Scoring.Acc(1, 2)))
        assertEquals(1.0, m.values.average(), 1e-9)
        val raw = (m.getValue("nws") + m.getValue("gfs")) / 2
        assertEquals(raw, m.getValue("hrrr"), 1e-9)
    }

    @Test fun weightsChangeTheCombinedCloud() {
        val t = rwT(RW_DATE, 12)
        val src = mapOf(
            "nws" to listOf(Weather.Hour(t, cloud = 90.0)),
            "gfs" to listOf(Weather.Hour(t, cloud = 20.0)),
            "ecmwf" to listOf(Weather.Hour(t, cloud = 20.0)),
        )
        assertEquals("equal weights: ordinary median", 20.0, Weather.combine(src).single().cloud!!, 1e-9)
        val w = mapOf("nws" to 5.0, "gfs" to 1.0, "ecmwf" to 1.0)
        assertEquals("trusting NWS", 90.0, Weather.combine(src, weights = w).single().cloud!!, 1e-9)
    }

    @Test fun scoringLineAndRecord() {
        val a = archiveWith()
        val now = 1012 * 3600L
        val line = Scoring.line(a, now)!!
        assertTrue(line, line.startsWith("Cloud calls right 100% (last 30 days)"))
        assertTrue(line, line.endsWith("best: NWS"))
        assertNull(Scoring.line(Scoring.Archive(), now))
        val few = Scoring.Archive()
        Scoring.addObs(few, Scoring.Obs(1010, 1, -1, "user", 0))
        assertTrue(Scoring.line(few, now)!!.contains("1 observation so far"))
        // record(): hours under 2 h ahead keep their earlier call; later ones are stored
        val rec = Scoring.Archive()
        val hrs = listOf(Weather.Hour(now + 3600, cloud = 40.0, rainMm = 0.1), Weather.Hour(now + 3 * 3600, cloud = 70.0, rainMm = 1.234))
        Scoring.record(rec, mapOf("nws" to hrs), emptyList(), now)
        assertNull(rec.fc[Scoring.hourOf(now + 3600)])
        assertEquals(Scoring.Call(70, 123), rec.fc[Scoring.hourOf(now + 3 * 3600)]!!["nws"])
        // prune drops what is older than 60 days
        rec.fc[-1000L] = hashMapOf("nws" to Scoring.Call(1, 1))
        Scoring.addObs(rec, Scoring.Obs(-1000L, 1, 1, "user", 0))
        Scoring.prune(rec, now)
        assertNull(rec.fc[-1000L]); assertTrue(rec.obs.isEmpty())
        assertNotNull("recent entries stay", rec.fc[Scoring.hourOf(now + 3 * 3600)])
        // JSON round trip
        val back = Scoring.decode(Scoring.encode(archiveWith()))
        assertEquals(12, back.obs.size)
        assertEquals(Scoring.Call(90, -1), back.fc[1003L]!!["nws"])
        assertTrue(Scoring.decode("not json").obs.isEmpty())
    }

    @Test fun scoringFileAndTaps() {
        Scoring.recordUser(ctx, "sunny")
        Scoring.recordUser(ctx, "rain")
        val a = Scoring.load(ctx)
        assertEquals("a second tap in the same hour replaces the first", 1, a.obs.size)
        assertEquals(1, a.obs[0].wet)                       // rain
        assertEquals(1, a.obs[0].cloudy)                    // rain implies cloud
        assertNotNull(Scoring.accuracyLine(ctx))
    }

    // ---- Rainbow clouds tile heuristic

    @Test fun cloudTilePixels() {
        val clear = 0x00FFFFFF
        val thick = 0xE6FFFFFF.toInt()                      // white, alpha 230
        val thin = 0x40FFFFFF                               // white, alpha 64
        assertEquals(0.0, CloudTile.fraction(clear), 1e-9)
        assertEquals(230 / 255.0, CloudTile.fraction(thick), 1e-9)
        assertEquals(1.0, CloudTile.fraction(0xFFFFFFFF.toInt()), 1e-9)
        assertEquals("opaque black is clear sky", 0.0, CloudTile.fraction(0xFF000000.toInt()), 1e-9)
        assertEquals("true", CloudTile.cloudy(IntArray(25) { thick })?.toString())
        assertEquals("false", CloudTile.cloudy(IntArray(25) { clear })?.toString())
        assertEquals("false", CloudTile.cloudy(IntArray(25) { thin })?.toString())
        assertEquals("true", CloudTile.cloudy(IntArray(25) { 0xFFFFFFFF.toInt() })?.toString())
        assertEquals("false", CloudTile.cloudy(IntArray(25) { 0xFF000000.toInt() })?.toString())
        // a mix is judged on the average: 12 thick + 13 clear = 0.43 → clear; 18 thick + 7 clear = 0.65 → cloudy
        assertEquals("false", CloudTile.cloudy(IntArray(25) { if (it < 12) thick else clear })?.toString())
        assertEquals("true", CloudTile.cloudy(IntArray(25) { if (it < 18) thick else clear })?.toString())
        assertNull(CloudTile.cloudy(IntArray(0)))
    }

    @Test fun cloudTileMathAndSnapshotId() {
        val o = CloudTile.tileFor(0.0, 0.0, 1)
        assertEquals(1, o.x); assertEquals(1, o.y); assertEquals(0.0, o.fx, 1e-6); assertEquals(0.0, o.fy, 1e-6)
        val b = CloudTile.tileFor(40.015, -105.27, 7)
        assertEquals(26, b.x); assertEquals(48, b.y)
        assertTrue(b.fx in 0.0..1.0 && b.fy in 0.0..1.0)
        assertEquals("1795640400", CloudTile.parseSnapshotId("1795640400\n"))
        assertEquals("1700000000", CloudTile.parseSnapshotId("""{"snapshot": 1700000000}"""))
        assertEquals("123", CloudTile.parseSnapshotId("""{"snapshot": "123"}"""))
        assertEquals("111", CloudTile.parseSnapshotId("[111, 222]"))
        assertNull(CloudTile.parseSnapshotId("oops"))
        assertNull(CloudTile.parseSnapshotId("""{"error": "no"}"""))
    }

    // ---- split runs

    private fun wetExcept(date: LocalDate, dryHours: Set<Int>) = rwDay { h ->
        if (h in dryHours) rwHour(date, h, rain = 0.0) else rwHour(date, h, rain = 2.0, pct = 80.0)
    }

    @Test fun splitRunFound() {
        val date = RW_DATE
        val run = rwRun(Weather.RunType.EASY, 70)
        val hours = wetExcept(date, setOf(7, 17))
        val sp = Weather.findSplit(hours, date, run, listOf(rwSun(date)), rwS, null, UTC)!!
        assertEquals(70, sp.minA + sp.minB)
        assertTrue(sp.minA >= Weather.SPLIT_MIN && sp.minB >= Weather.SPLIT_MIN)
        assertEquals(rwT(date, 7), sp.first.start)
        assertEquals(rwT(date, 17), sp.second.start)
        assertTrue(Weather.acceptable(sp.first, rwS) && Weather.acceptable(sp.second, rwS))
        val label = Weather.splitLabel(sp, UTC)
        assertTrue(label, label.startsWith("Split: ") && label.contains("07:00") && label.contains("17:00"))
        // the day plan carries it into the summary
        val plan = rwPlan(date, hours, run = run)
        assertNotNull(plan.split)
        assertTrue(plan.summary.suggestion.startsWith("Split: "))
        assertTrue(plan.summary.short.startsWith("Split: "))
    }

    @Test fun splitRunNotNeeded() {
        val date = RW_DATE
        val run = rwRun(Weather.RunType.EASY, 70)
        val dry = rwDay { rwHour(date, it) }
        assertNull("a single window works", Weather.findSplit(dry, date, run, listOf(rwSun(date)), rwS, null, UTC))
        assertNull(rwPlan(date, dry, run = run).split)
        val allWet = wetExcept(date, emptySet())
        assertNull("no good window at all", Weather.findSplit(allWet, date, run, listOf(rwSun(date)), rwS, null, UTC))
        val gaps = wetExcept(date, setOf(7, 17))
        assertNull("nothing planned", Weather.findSplit(gaps, date, run.copy(planned = false), listOf(rwSun(date)), rwS, null, UTC))
        assertNull("too short to split", Weather.findSplit(gaps, date, rwRun(Weather.RunType.EASY, 40), listOf(rwSun(date)), rwS, null, UTC))
        // windows that touch (a dry hour split in two) are not "two windows": they need an hour between them
        val oneGap = wetExcept(date, setOf(7, 8))
        val s2 = Weather.findSplit(oneGap, date, rwRun(Weather.RunType.EASY, 90), listOf(rwSun(date)), rwS, null, UTC)
        assertNull(s2)
    }

    @Test fun splitRunSkipsWindowsAlreadyStarted() {
        val date = RW_DATE
        val run = rwRun(Weather.RunType.EASY, 70)
        val gaps = wetExcept(date, setOf(7, 17))
        val noon = rwT(date, 12)
        assertNull("the morning slot has gone", Weather.findSplit(gaps, date, run, listOf(rwSun(date)), rwS, noon, UTC))
    }

    // ---- swap with another day

    private fun rwWorkout(name: String, date: LocalDate, id: Long?, status: WorkoutStatus = WorkoutStatus.PLANNED) =
        Workout(name, "Run", 3600, 50, 10000.0, status, date.toString(), eventId = id, startLocal = "${date}T07:00:00")

    private fun swapPlans(wet: Set<Int>, week: List<Workout>): List<Weather.DayPlan> = (0..2).map { i ->
        val d = RW_DATE.plusDays(i.toLong())
        val hours = if (i in wet) rwDay { rwHour(d, it, rain = 2.0, pct = 90.0) } else rwDay { rwHour(d, it) }
        Weather.plan(d, hours, emptyList(), listOf(rwSun(d)), Weather.runOf(week, d.toString()), rwS, null, UTC)
    }

    // ---- watch closely

    @Test fun watchAutoRule() {
        assertEquals("narrow window ⚠", Watch.autoReason(true, false, false, true, 5, 5))
        assertEquals("sources disagree (3/5 agree)", Watch.autoReason(true, false, false, false, 3, 5))
        assertNull("70% is not below 70%", Watch.autoReason(true, false, false, false, 7, 10))
        assertNotNull(Watch.autoReason(true, false, false, false, 69, 100))
        assertNull(Watch.autoReason(true, false, false, false, 4, 5))
        assertNull("one source can't disagree", Watch.autoReason(true, false, false, false, 0, 1))
        assertNull("not a run day", Watch.autoReason(false, false, false, true, 1, 5))
        assertNull("already run", Watch.autoReason(true, true, false, true, 1, 5))
        assertNull("window has passed", Watch.autoReason(true, false, true, true, 1, 5))
    }

    @Test fun watchToggleAndEvaluate() {
        assertFalse(Watch.isOn(ctx))
        assertTrue(Watch.toggle(ctx))
        assertTrue(Watch.isOn(ctx)); assertEquals("you asked", Watch.reason(ctx))
        assertFalse(Watch.toggle(ctx))
        assertFalse(Watch.isOn(ctx)); assertNull(Watch.reason(ctx))
        Watch.evaluate(ctx)                                  // no location: nothing happens
        assertFalse(Watch.isOn(ctx))
    }

    @Test fun shiftMessageInWatchMode() {
        val old = Weather.Sig(rwT(RW_DATE, 7), rwT(RW_DATE, 8), emptySet())
        val moved10 = Weather.Sig(rwT(RW_DATE, 7, 10), rwT(RW_DATE, 8, 10), emptySet())
        assertNull("normally 10 minutes is ignored", Weather.shiftMessage(old, moved10, UTC))
        assertNotNull("watching: any change counts", Weather.shiftMessage(old, moved10, UTC, any = true))
        assertNull(Weather.shiftMessage(old, old, UTC, any = true))
    }

    // ---- whole chain: snapshot with event ids, split and swap on the made-up forecast

    @Test fun snapshotKeepsEventIds() {
        Fixture.seed(ctx)
        val snap = Prefs.snapshot(ctx)!!
        assertTrue(snap.week.filter { it.status == WorkoutStatus.PLANNED }.all { it.eventId != null && it.startLocal != null })
        assertEquals(snap.ahead.size, snap.ahead.count { it.eventId != null })
        val back = Snapshot.fromJson(snap.toJson())!!
        assertEquals(snap.ahead, back.ahead)
        assertEquals(snap.week, back.week)
    }

    @Test fun fixtureSplit() {
        Fixture.seed(ctx)
        val tomorrow = LocalDate.now().plusDays(1)
        try {
            // tomorrow: rain all day except 07:00 and 18:00 (low UV there)
            WxFixture.tweak = { day, hour, p ->
                if (day != 1) p
                else if (hour in listOf(7, 18)) WxFixture.P(p.temp, p.cloud, 0.5, 0.0, p.dew, p.wind)
                else if (hour in 5..21) WxFixture.P(p.temp, p.cloud, 0.5, 2.0, p.dew, p.wind)
                else p
            }
            WxFixture.seed(ctx)
            val snap = Prefs.snapshot(ctx)!!
            val run = Workout("Easy + strides", "Run", 4200, 55, 12000.0, WorkoutStatus.PLANNED, tomorrow.toString(), eventId = 777L, startLocal = "${tomorrow}T07:00:00")
            Prefs.saveSnapshot(ctx, snap.copy(
                week = snap.week.filter { it.date != tomorrow.toString() },
                ahead = snap.ahead.filter { it.date != tomorrow.toString() } + run), 400)
            val plan = RunWindows.plan(ctx, tomorrow)!!
            assertTrue("a planned 70 min run", plan.run.planned && plan.run.minutes == 70)
            assertNotNull("tomorrow is split: ${plan.summary.suggestion}", plan.split)
            assertTrue(plan.window!!.wet)
        } finally { WxFixture.tweak = null }
    }

    // ================================================================ missed-session swaps

    private val swMon: LocalDate = LocalDate.of(2026, 11, 23)   // a Monday
    private fun swS(id: Long, name: String, kind: Swaps.Kind, min: Int) = Swaps.Session(id, name, kind, min)
    private fun swWeek(mon: LocalDate, base: Long, kinds: List<Swaps.Kind>): List<Swaps.Slot> = kinds.mapIndexed { i, k ->
        Swaps.Slot(mon.plusDays(i.toLong()), listOf(swS(base + i, "${k.name} $i", k, when (k) { Swaps.Kind.LONG -> 120; Swaps.Kind.EASY -> 50; else -> 70 })))
    }
    private val swPattern = listOf(Swaps.Kind.EASY, Swaps.Kind.WORKOUT, Swaps.Kind.EASY, Swaps.Kind.WORKOUT, Swaps.Kind.EASY, Swaps.Kind.WORKOUT, Swaps.Kind.LONG)
    private fun swSlots(): List<Swaps.Slot> = swWeek(swMon, 0, swPattern) + swWeek(swMon.plusDays(7), 10, swPattern)
    private val swTwo: (LocalDate) -> Swaps.DayWin = { Swaps.DayWin(2, listOf(7 * 60, 16 * 60)) }
    private val swOne: (LocalDate) -> Swaps.DayWin = { Swaps.DayWin(1) }
    private fun swMoves(o: Swaps.Option) = o.changes.filterIsInstance<Swaps.Change.Move>().associate { it.eventId to it.to }
    private fun swDoubles(o: Swaps.Option) = o.changes.filterIsInstance<Swaps.Change.AddDouble>().map { it.date }

    @Test fun swapsTuesdayWorkoutMissed() {
        assertEquals(java.time.DayOfWeek.MONDAY, swMon.dayOfWeek)
        val slots = swSlots()
        val tue = swMon.plusDays(1)
        val missed = slots[1].sessions[0]
        val opts = Swaps.options(missed, tue, slots, swTwo, swMon)
        assertTrue(opts.size in 1..3)
        val o = opts.first { it.id == "shift" }
        val m = swMoves(o)
        assertEquals("A to Wed", swMon.plusDays(2), m[1L])
        assertEquals("easy pushed to Thu", swMon.plusDays(3), m[2L])
        assertEquals("B to Fri", swMon.plusDays(4), m[3L])
        assertEquals("easy pushed to Sat", swMon.plusDays(5), m[4L])
        assertNull("long stays on Sunday", m[6L])
        val leave = o.changes.filterIsInstance<Swaps.Change.LeaveInPlace>()
        assertEquals("C is left in place", listOf(5L), leave.map { it.eventId })
        assertEquals(swMon.plusDays(5), leave[0].date)
        assertEquals("one double a week: Wed", listOf(swMon.plusDays(2)), swDoubles(o))
        assertTrue(o.changes.filterIsInstance<Swaps.Change.AddDouble>().all { it.minutes == 30 })
        assertTrue("nothing past this Sunday", o.changes.all { !it.date.isAfter(swMon.plusDays(6)) })
        val sat = o.rows.first { it.date == swMon.plusDays(5) }
        assertTrue(sat.after.any { it.kind == Swaps.Kind.EASY && it.tag != Swaps.Tag.DOUBLE })
        assertTrue(sat.after.any { it.tag == Swaps.Tag.SKIP })
        val wed = o.rows.first { it.date == swMon.plusDays(2) }
        assertTrue(wed.after.any { it.tag == Swaps.Tag.DOUBLE && it.startMin == 16 * 60 })
        for (op in opts) assertEquals(op.id, emptyList<Pair<LocalDate, LocalDate>>(), Swaps.adjacencyViolations(op, missed, tue, slots))
    }

    @Test fun swapsSaturdaySpillsIntoNextWeek() {
        val slots = swSlots()
        val sat = swMon.plusDays(5)
        val missed = slots[5].sessions[0]
        // only next Tuesday has two good windows
        val win: (LocalDate) -> Swaps.DayWin = { if (it == swMon.plusDays(8)) Swaps.DayWin(2, listOf(7 * 60, 17 * 60)) else Swaps.DayWin(1) }
        val opts = Swaps.options(missed, sat, slots, win, sat)
        val o = opts.first { it.id == "shift" }
        val m = swMoves(o)
        assertEquals("workout to Sun", swMon.plusDays(6), m[5L])
        assertEquals("long to Mon", swMon.plusDays(7), m[6L])
        assertEquals("easy to Tue", swMon.plusDays(8), m[10L])
        assertEquals("workout to Wed", swMon.plusDays(9), m[11L])
        assertNull("next Sunday's long run stays", m[16L])
        assertTrue("double on Tue", swMon.plusDays(8) in swDoubles(o))
        val sunNext = swMon.plusDays(13)
        assertTrue("nothing past next Sunday", o.changes.all { !it.date.isAfter(sunNext) })
        assertEquals(sunNext, Swaps.horizon(sat))
        for (op in opts) assertEquals(op.id, emptyList<Pair<LocalDate, LocalDate>>(), Swaps.adjacencyViolations(op, missed, sat, slots))
    }

    @Test fun swapsThursdayWorkoutNoReshuffle() {
        val slots = swSlots()
        val thu = swMon.plusDays(3)
        val tue = swMon.plusDays(1)
        // marked on Tuesday as a planned miss for Thursday
        val opts = Swaps.options(slots[3].sessions[0], thu, slots, swTwo, tue)
        assertEquals(1, opts.size)
        val o = opts[0]
        assertTrue("nothing moves", o.changes.none { it is Swaps.Change.Move })
        assertEquals(listOf(swMon.plusDays(4)), swDoubles(o))
        assertEquals(listOf(3L), o.changes.filterIsInstance<Swaps.Change.LeaveInPlace>().map { it.eventId })
    }

    @Test fun swapsLongRunMissed() {
        val slots = swSlots()
        val sun = swMon.plusDays(6)
        val missed = slots[6].sessions[0]
        val opts = Swaps.options(missed, sun, slots, swTwo, sun)
        val o = opts.first { it.id == "shift" }
        val m = swMoves(o)
        assertEquals("long to Monday", swMon.plusDays(7), m[6L])
        assertEquals("the day after is easy", swMon.plusDays(8), m[10L])
        assertEquals("workout moves on", swMon.plusDays(9), m[11L])
        assertTrue(o.changes.all { !it.date.isAfter(Swaps.horizon(sun)) })
        for (op in opts) assertEquals(op.id, emptyList<Pair<LocalDate, LocalDate>>(), Swaps.adjacencyViolations(op, missed, sun, slots))
    }

    @Test fun swapsTtIsAddedToNextSaturdayAndRaceNeverMoves() {
        val tt = swS(50, "5K TT", Swaps.Kind.TT, 40)
        val base = swWeek(swMon, 0, swPattern)
        val slots = base.map { if (it.date == swMon.plusDays(1)) Swaps.Slot(it.date, listOf(tt)) else it }
        val o = Swaps.options(tt, swMon.plusDays(1), slots, swTwo, swMon).single()
        val copy = o.changes.filterIsInstance<Swaps.Change.AddCopy>().single()
        assertEquals(swMon.plusDays(5), copy.date)
        assertTrue("that Saturday's workout stays", o.changes.none { it is Swaps.Change.Move || it is Swaps.Change.LeaveInPlace })
        assertTrue(o.rows.first { it.date == copy.date }.after.size == 2)
        // a Saturday that already has a TT or race is skipped
        val busy = slots.map { if (it.date == swMon.plusDays(5)) Swaps.Slot(it.date, listOf(swS(51, "Race", Swaps.Kind.RACE, 60))) else it }
        assertTrue(Swaps.options(tt, swMon.plusDays(1), busy, swTwo, swMon).isEmpty())
        // races never move
        assertTrue(Swaps.options(swS(51, "Race", Swaps.Kind.RACE, 60), swMon.plusDays(5), busy, swTwo, swMon).isEmpty())
    }

    @Test fun swapsEasyMissedDoublePlacement() {
        val slots = swSlots()
        // Mon easy missed. Wed and Fri have two windows; Sunday (long) too but never gets a double
        val win: (LocalDate) -> Swaps.DayWin = {
            val dow = it.dayOfWeek.value
            if (dow == 3 || dow == 5 || dow == 7) Swaps.DayWin(2, listOf(7 * 60, 17 * 60)) else Swaps.DayWin(1)
        }
        val opts = Swaps.options(slots[0].sessions[0], swMon, slots, win, swMon)
        assertEquals(swMon.plusDays(2), (opts[0].changes.single() as Swaps.Change.AddDouble).date)
        assertEquals(30, (opts[0].changes.single() as Swaps.Change.AddDouble).minutes)
        assertTrue(opts.all { o -> swDoubles(o).none { it.dayOfWeek == java.time.DayOfWeek.SUNDAY } })
        assertTrue("alternatives use other eligible days", opts.size >= 2 && swDoubles(opts[1]).single() == swMon.plusDays(4))
        // nobody has two windows: falls back to the next easy day
        val one = Swaps.options(slots[0].sessions[0], swMon, slots, swOne, swMon)
        assertEquals(listOf(swMon.plusDays(2)), swDoubles(one.single()))
        assertEquals(1, Swaps.options(slots[0].sessions[0], swMon, slots, swOne, swMon).size)
    }

    @Test fun swapsNeverBreakTheDoubleRules() {
        val slots = swSlots()
        for (i in 0..6) {
            val none = Swaps.options(slots[i].sessions[0], slots[i].date, slots, swTwo, slots[i].date) { false }
            assertTrue("day $i: no double when none is allowed", none.all { swDoubles(it).isEmpty() })
            for (o in Swaps.options(slots[i].sessions[0], slots[i].date, slots, swTwo, slots[i].date)) assertTrue("day $i ${o.id}", swDoubles(o).groupBy { Doubles.monday(it) }.all { it.value.size == 1 })
        }
        assertTrue("a missed Thursday workout still has a way back", Swaps.options(slots[3].sessions[0], slots[3].date, slots, swTwo, slots[3].date) { false }.isNotEmpty())
    }

    @Test fun swapsHorizonByWeekday() {
        for (i in 0..4) assertEquals(swMon.plusDays(6), Swaps.horizon(swMon.plusDays(i.toLong())))
        assertEquals(swMon.plusDays(13), Swaps.horizon(swMon.plusDays(5)))
        assertEquals(swMon.plusDays(13), Swaps.horizon(swMon.plusDays(6)))
    }

    @Test fun swapsDoubleIsSixtyPercentOfMedianEasyRounded() {
        fun slotsOf(vararg mins: Int) = mins.mapIndexed { i, m -> Swaps.Slot(swMon.plusDays(i.toLong()), listOf(swS(i.toLong(), "e", Swaps.Kind.EASY, m))) }
        assertEquals(30, Swaps.doubleMinutes(slotsOf(50), swMon))
        assertEquals(30, Swaps.doubleMinutes(slotsOf(40, 50, 60), swMon))
        assertEquals(30, Swaps.doubleMinutes(slotsOf(45, 55), swMon))
        assertEquals(35, Swaps.doubleMinutes(slotsOf(55), swMon))
        assertEquals(25, Swaps.doubleMinutes(slotsOf(45), swMon))
        assertEquals("no easy run planned", 30, Swaps.doubleMinutes(emptyList(), swMon))
    }

    @Test fun swapsNoAdjacencyViolationsAndStayInHorizon() {
        val wins = listOf(swTwo, swOne, { d: LocalDate -> if (d.dayOfWeek.value % 2 == 0) Swaps.DayWin(0) else Swaps.DayWin(2, listOf(7 * 60, 16 * 60)) })
        val patterns = listOf(
            swPattern,
            listOf(Swaps.Kind.EASY, Swaps.Kind.WORKOUT, Swaps.Kind.EASY, Swaps.Kind.EASY, Swaps.Kind.WORKOUT, Swaps.Kind.EASY, Swaps.Kind.LONG),
            listOf(Swaps.Kind.WORKOUT, Swaps.Kind.EASY, Swaps.Kind.WORKOUT, Swaps.Kind.EASY, Swaps.Kind.EASY, Swaps.Kind.WORKOUT, Swaps.Kind.LONG),
        )
        for (pat in patterns) {
            val slots = swWeek(swMon, 0, pat) + swWeek(swMon.plusDays(7), 10, pat)
            for (i in 0..6) {
                val missed = slots[i].sessions[0]
                val d0 = slots[i].date
                for (w in wins) for (op in Swaps.options(missed, d0, slots, w, d0)) {
                    assertTrue("$pat day $i ${op.id}", op.changes.all { !it.date.isAfter(Swaps.horizon(d0)) })
                    assertEquals("$pat day $i ${op.id}", emptyList<Pair<LocalDate, LocalDate>>(), Swaps.adjacencyViolations(op, missed, d0, slots))
                    assertTrue(op.moves == op.changes.count { it is Swaps.Change.Move })
                }
            }
        }
    }

    @Test fun swapsAvoidDaysWithoutGoodWindow() {
        val slots = swSlots()
        val tue = swMon.plusDays(1)
        val wedBad: (LocalDate) -> Swaps.DayWin = { if (it == swMon.plusDays(2)) Swaps.DayWin(0) else Swaps.DayWin(2, listOf(7 * 60, 16 * 60)) }
        val opts = Swaps.options(slots[1].sessions[0], tue, slots, wedBad, swMon)
        val best = opts.first()
        assertTrue("the best option doesn't put the workout on the bad day", swMoves(best)[1L] != swMon.plusDays(2))
    }

    @Test fun swapsDetectionRules() {
        val d0 = RW_DATE
        val wet = swapPlans(setOf(1), listOf(rwWorkout("Easy run", d0.plusDays(1), 7)))[1]
        assertEquals("heavy rain all day", Swaps.atRisk(wet, rwS))
        val dry = swapPlans(emptySet(), listOf(rwWorkout("Easy run", d0.plusDays(1), 7)))[1]
        assertNull(Swaps.atRisk(dry, rwS))
        val done = swapPlans(setOf(1), listOf(rwWorkout("Easy run", d0.plusDays(1), 7, WorkoutStatus.DONE)))[1]
        assertNull("a run that is done is never at risk", Swaps.atRisk(done, rwS))
        val none = swapPlans(setOf(1), emptyList())[1]
        assertNull("no run planned", Swaps.atRisk(none, rwS))
        assertFalse(Swaps.isMissedNow(dry, 20 * 60))
        assertTrue("after 21:00 a planned run that isn't done counts as missed", Swaps.isMissedNow(dry, 21 * 60 + 1))
        assertFalse(Swaps.isMissedNow(done, 22 * 60))
        // good windows: a dry day has two, a wet day none
        val hours = rwDay { rwHour(d0, it) }
        val dryPlan = rwPlan(d0, hours)
        val gw = Swaps.goodWindows(dryPlan, rwS, listOf(rwSun(d0)), UTC, 30, null)
        assertEquals(2, gw.count); assertEquals(2, gw.times.size); assertTrue(gw.times[0] < gw.times[1])
        val wetPlan = rwPlan(d0, rwDay { rwHour(d0, it, rain = 2.0, pct = 90.0) })
        assertEquals(0, Swaps.goodWindows(wetPlan, rwS, listOf(rwSun(d0)), UTC, 30, null).count)
        assertEquals("no forecast counts as one window", 1, Swaps.goodWindows(rwPlan(d0, emptyList()), rwS, emptyList(), UTC, 30, null).count)
    }

    // ================================================================ Fitness & fatigue page

    private val fsToday = LocalDate.of(2026, 3, 2) // a Monday

    /** 100 days of Fitness ending at [now], rising [rate28] over every 28 days; Fatigue = Fitness − [form] today. */
    private fun fsDays(now: Double, rate28: Double, form: Double): List<Day> = (100 downTo 0).map { i ->
        val c = now - rate28 * i / 28.0
        Day(fsToday.minusDays(i.toLong()).toString(), c, if (i == 0) c - form else c)
    }

    private fun fsRun(name: String, dayOffset: Long, min: Int, load: Int, id: Long, hour: Int = 7) = Workout(
        name, "Run", min * 60, load, 0.0, WorkoutStatus.PLANNED, fsToday.plusDays(dayOffset).toString(), eventId = id,
        startLocal = "${fsToday.plusDays(dayOffset)}T%02d:00:00".format(hour))

    private fun fsWeek() = listOf(
        fsRun("Easy run", 0, 50, 30, 1), fsRun("3x10' SubT", 1, 70, 65, 2), fsRun("Easy run", 2, 50, 30, 3),
        fsRun("3x10' SubT", 3, 70, 65, 4), fsRun("Easy run", 4, 50, 30, 5), fsRun("Easy run", 5, 40, 24, 6),
        fsRun("Long run 26 km", 6, 130, 120, 7),
    )

    private fun fsSnap(rate28: Double, now: Double = 55.0, form: Double = 0.0, week: List<Workout> = fsWeek(), races: List<Race> = emptyList(), runs: List<RunMetric> = emptyList()) =
        Snapshot(0L, fsToday.toString(), fsDays(now, rate28, form), emptyList(), week = week, races = races, runs = runs)

    @Test fun fitnessVerdictThresholds() {
        val c = FitnessPlan::classify
        assertEquals(FitnessPlan.Status.TOO_FAST, c(6.1, false))
        assertEquals(FitnessPlan.Status.BUILDING_FAST, c(6.0, false))
        assertEquals(FitnessPlan.Status.BUILDING_FAST, c(4.1, false))
        assertEquals(FitnessPlan.Status.ON_TRACK, c(4.0, false))
        assertEquals(FitnessPlan.Status.ON_TRACK, c(3.0, false))
        assertEquals(FitnessPlan.Status.ON_TRACK, c(2.0, false))
        assertEquals(FitnessPlan.Status.SLIGHTLY_BEHIND, c(1.99, false))
        assertEquals(FitnessPlan.Status.SLIGHTLY_BEHIND, c(0.0, false))
        assertEquals(FitnessPlan.Status.BEHIND, c(-0.1, false))
        assertEquals(FitnessPlan.Status.TAPER_OK, c(-2.0, true))
        assertEquals(FitnessPlan.Status.TAPER_BUILDING, c(2.0, true))
        assertEquals(FitnessPlan.Status.TAPER_DROPPING, c(-7.0, true))
        // colours: amber for slightly behind / building fast, red for behind / too fast
        assertEquals(0xFFFFC53D.toInt(), FitnessPlan.Status.SLIGHTLY_BEHIND.color)
        assertEquals(0xFFFFC53D.toInt(), FitnessPlan.Status.BUILDING_FAST.color)
        assertEquals(0xFFFF7A7A.toInt(), FitnessPlan.Status.BEHIND.color)
        assertEquals(0xFFFF7A7A.toInt(), FitnessPlan.Status.TOO_FAST.color)
        val ok = FitnessPlan.call(fsSnap(3.0))!!
        assertEquals(FitnessPlan.Status.ON_TRACK, ok.status)
        assertEquals("On track: fitness +3 this month (+0.8 this week), form in the grey zone.", ok.sentence)
        assertEquals(0.75, ok.rate7, 1e-9)
        val behind = FitnessPlan.call(fsSnap(-1.0, form = 12.0))!!
        assertEquals(FitnessPlan.Status.BEHIND, behind.status)
        assertTrue(behind.sentence, behind.sentence.contains("fitness −1 this month") && behind.sentence.contains("above the grey zone (fresh)"))
        assertTrue(FitnessPlan.call(fsSnap(3.0, form = -15.0))!!.sentence.contains("below the grey zone (tired)"))
        assertEquals(FitnessPlan.Status.BUILDING_FAST, FitnessPlan.call(fsSnap(5.0))!!.status)
        assertEquals(FitnessPlan.Status.TOO_FAST, FitnessPlan.call(fsSnap(7.0))!!.status)
        // inside an A race's 14-day taper the target is the taper plan (7-day change)
        val race = Race(fsToday.plusDays(10).toString(), "Spring Marathon", "Run", "RACE_A")
        assertEquals(FitnessPlan.Status.TAPER_OK, FitnessPlan.call(fsSnap(-4.0, races = listOf(race)))!!.status)
        // ... but a C race 10 days out is not in its 5-day window
        val c10 = Race(fsToday.plusDays(10).toString(), "Parkrun", "Run", "RACE_C")
        assertEquals(FitnessPlan.Status.BEHIND, FitnessPlan.call(fsSnap(-4.0, races = listOf(c10)))!!.status)
        // projected form (Sunday, next week) goes in the sentence
        val sun = fsToday.plusDays(6); val next = sun.plusDays(7)
        val withProj = fsSnap(3.0).copy(proj = listOf(Day(sun.toString(), 56.0, 54.0), Day(next.toString(), 58.0, 62.0)))
        assertTrue(FitnessPlan.call(withProj)!!.sentence.endsWith("Projected form: Sunday +2, next week −4."))
    }

    private fun fsPlan(perDay: Double, days: Int, now: Double = 55.0) =
        (1..days).map { i -> Day(fsToday.plusDays(i.toLong()).toString(), now + perDay * i, now + perDay * i) }

    @Test fun planHorizonWithoutRace() {
        val sunday = fsToday.plusDays(6)
        // no race: fetch at least 16 weeks; a race further out stretches it to the race
        assertEquals(fsToday.plusDays(112), PlanHorizon.fetchTo(fsToday, null))
        assertEquals(fsToday.plusDays(200), PlanHorizon.fetchTo(fsToday, fsToday.plusDays(200)))
        val fetchTo = PlanHorizon.fetchTo(fsToday, null)
        val dates = listOf(fsToday.plusDays(3), fsToday.plusDays(70), fsToday.plusDays(100), fsToday.plusDays(150)).map { it.toString() + "T07:00:00" }
        val end = PlanHorizon.planEnd(fsToday, dates, fetchTo)
        assertEquals(fsToday.plusDays(100), end)   // beyond the fetch window is ignored
        val to = PlanHorizon.projectTo(fsToday, sunday, emptyList(), end, fetchTo)
        assertTrue(to >= fsToday.plusDays(112 - 12))
        assertEquals(end, to)                      // projection ends on the last planned day
        // a short plan still projects two weeks so the week maths has data
        assertEquals(fsToday.plusDays(14), PlanHorizon.projectTo(fsToday, sunday, emptyList(), fsToday.plusDays(5), fetchTo))
        assertNull(PlanHorizon.planEnd(fsToday, emptyList(), fetchTo))
    }

    @Test fun planEndSerialisesAndOldJsonStillLoads() {
        val t = fsToday.toString()
        val snap = Snapshot(1L, t, listOf(Day(t, 50.0, 45.0)), emptyList(), planEnd = fsToday.plusDays(90).toString())
        assertEquals(fsToday.plusDays(90).toString(), Snapshot.fromJson(snap.toJson())!!.planEnd)
        val old = org.json.JSONObject(snap.toJson()).also { it.remove("planEnd") }.toString()
        assertNull(Snapshot.fromJson(old)!!.planEnd)
        assertNull(Snapshot.fromJson(Snapshot(1L, t, listOf(Day(t, 50.0, 45.0)), emptyList()).toJson())!!.planEnd)
    }

    @Test fun fitnessBandWithoutRaceFollowsThePlan() {
        val plain = FitnessPlan.band(fsSnap(3.0))!!
        assertNull(plain.race); assertEquals(fsToday.plusWeeks(8), plain.end)
        val long = FitnessPlan.band(fsSnap(3.0).copy(planEnd = fsToday.plusDays(90).toString()))!!
        assertNull(long.race); assertNull(long.taperStart)
        assertEquals(fsToday.plusDays(90), long.end)
        assertEquals(fsToday.minusWeeks(12), long.start)
        // rolling band: +2..+4 per 28 days, not capped
        assertEquals(long.lo[0] + 2.0 * 3, long.lo[84], 1e-9)
        assertEquals(long.hi[0] + 4.0 * 3, long.hi[84], 1e-9)
        assertTrue(long.hi.last() > long.hi[84])
        // capped at 16 weeks ahead
        val far = FitnessPlan.band(fsSnap(3.0).copy(planEnd = fsToday.plusDays(300).toString()))!!
        assertEquals(fsToday.plusWeeks(16), far.end)
    }

    @Test fun verdictCreditsARecoveringPlan() {
        val behind = fsSnap(-1.0).copy(proj = fsPlan(4.0 / 28, 60), planEnd = fsToday.plusDays(60).toString())
        val c = FitnessPlan.call(behind)!!
        assertEquals(FitnessPlan.Status.BEHIND, c.status)
        assertEquals(0xFFFFC53D.toInt(), c.color)
        assertTrue(c.sentence, c.sentence.startsWith("Behind over the last month, but your plan gets you back on track (+4 by 30 Mar)."))
        // the plan ends sooner than 28 days: read at the end of the plan
        val short = behind.copy(planEnd = fsToday.plusDays(15).toString())
        assertTrue(FitnessPlan.call(short)!!.sentence, FitnessPlan.call(short)!!.sentence.contains("(+2 by 17 Mar)"))
        // a plan that stays flat does not rescue it
        val flat = fsSnap(-1.0).copy(proj = fsPlan(0.0, 60), planEnd = fsToday.plusDays(60).toString())
        assertEquals(FitnessPlan.Status.BEHIND.color, FitnessPlan.call(flat)!!.color)
        assertFalse(FitnessPlan.call(flat)!!.sentence.contains("your plan"))
        // on track but the plan dips
        val dip = fsSnap(3.0).copy(proj = fsPlan(-3.0 / 28, 60), planEnd = fsToday.plusDays(60).toString())
        val d = FitnessPlan.call(dip)!!
        assertEquals(FitnessPlan.Status.ON_TRACK, d.status)
        assertTrue(d.sentence, d.sentence.endsWith("Plan dips to −3 by 30 Mar."))
        // thresholds unchanged without a plan
        assertEquals(FitnessPlan.Status.BEHIND.color, FitnessPlan.call(fsSnap(-1.0))!!.color)
    }

    @Test fun fitnessGreyZoneBoundsAreFormZones() {
        assertTrue(FitnessPlan.inGrey(-10.0)); assertTrue(FitnessPlan.inGrey(4.9))
        assertFalse(FitnessPlan.inGrey(-10.1)); assertFalse(FitnessPlan.inGrey(5.0))
    }

    @Test fun fitnessNeededWeeklyLoad() {
        // steady state: holding Fitness at 50 takes 50 a day
        assertEquals(350.0, FitnessPlan.weeklyLoadFor(50.0, 0.0), 1e-6)
        val weekly = FitnessPlan.weeklyLoadFor(50.0, 4.0)
        val r = Math.exp(-7.0 / 42.0)   // intervals: exp form
        assertEquals(7 * (54.0 - 50.0 * r) / (1 - r), weekly, 1e-6)
        assertEquals(532.4, weekly, 0.5)
        var ctl = 50.0
        repeat(7) { ctl += (weekly / 7 - ctl) * (1 - Math.exp(-1.0 / 42.0)) }
        assertEquals(54.0, ctl, 1e-9)
        assertTrue(FitnessPlan.weeklyLoadFor(60.0, 4.0) > weekly)
        // +0.75 a week with form in the grey zone: balanced (form 0) keeps the plain +0.75 load
        val (bal, limited) = FitnessPlan.neededWeekly(50.0, 50.0)
        assertEquals(FitnessPlan.weeklyLoadFor(50.0, 0.75), bal, 1e-6)
        assertFalse(limited)
        val f = FitnessPlan.formAfterWeek(50.0, 50.0, bal / 7)
        assertTrue("form $f in grey zone", FitnessPlan.inGrey(f))
        // very tired start (form −25): the load is capped so the week still ends in the grey zone... or the nearest bound
        val (tired, tl) = FitnessPlan.neededWeekly(50.0, 75.0)
        val ft = FitnessPlan.formAfterWeek(50.0, 75.0, tired / 7)
        assertTrue("form $ft", ft >= FormZone.GREY.lower - 1e-6 && ft < FormZone.GREY.upper)
        assertTrue(tl || ft >= -10 - 1e-6)
        // very fresh start (form +25): needs enough load to come back to +5
        val (fresh, fl) = FitnessPlan.neededWeekly(50.0, 25.0)
        assertTrue(FitnessPlan.formAfterWeek(50.0, 25.0, fresh / 7) <= 5.0 + 1e-6)
        assertTrue(fl); assertTrue(fresh > FitnessPlan.weeklyLoadFor(50.0, 0.75))
        // the page starts the week from last Sunday's Fitness and Fatigue
        val days = fsDays(55.0, 3.0, 0.0)
        val st = FitnessPlan.shortTerm(fsSnap(3.0))!!
        val sunday = days.first { it.date == fsToday.minusDays(1).toString() }
        assertEquals(FitnessPlan.neededWeekly(sunday.ctl, sunday.atl).first.roundToInt(), st.needed)
        assertEquals(0, st.done)
        assertEquals(30 + 65 + 30 + 65 + 30 + 24 + 120, st.planned)
    }

    @Test fun fitnessBehindSuggestionsRespectRules() {
        for (snap in listOf(fsSnap(-0.5), fsSnap(-0.5, form = 12.0))) {
            val sg = FitnessPlan.suggestions(snap)
            assertTrue(sg.isNotEmpty())
            assertTrue("at most 3 a week", sg.count { it.week == 0 } <= 3)
            assertTrue("all adds", sg.all { it.loadDelta > 0 && it.applicable })
            assertEquals("smallest change first", sg.map { it.loadDelta }, sg.map { it.loadDelta }.sorted())
            val longDay = fsToday.plusDays(6)
            val doubles = sg.flatMap { it.changes }.filterIsInstance<FitnessPlan.Change.AddDouble>()
            assertTrue("a double is offered", doubles.isNotEmpty())
            for (dbl in doubles) {
                assertTrue("never on the long-run day", dbl.date != longDay)
                assertTrue("not today", dbl.date.isAfter(fsToday))
                assertEquals("60% of the median easy run (50 min)", 30, dbl.minutes)
            }
            val long = sg.first { it.id == "w0-long-up" }.changes.single() as FitnessPlan.Change.Resize
            assertEquals(longDay, long.date); assertEquals(130, long.fromMin); assertEquals(150, long.toMin) // behind: +20
            assertEquals((20 * 120 / 130.0).roundToInt(), long.loadDelta)
            assertEquals(130 * 60, long.fromSec)
            val easy = sg.first { it.id == "w0-easy-up" }.changes.filterIsInstance<FitnessPlan.Change.Resize>()
            assertTrue(easy.all { it.toMin == it.fromMin + 10 })
        }
        // slightly behind: +10
        val slight = FitnessPlan.suggestions(fsSnap(1.0)).first { it.id == "w0-long-up" }.changes.single() as FitnessPlan.Change.Resize
        assertEquals(140, slight.toMin)
        // on track, building fast, or tapering as planned: nothing to add
        assertTrue(FitnessPlan.suggestions(fsSnap(3.0)).isEmpty())
        assertTrue(FitnessPlan.suggestions(fsSnap(5.0)).isEmpty())
        assertTrue(FitnessPlan.suggestions(fsSnap(-4.0, races = listOf(Race(fsToday.plusDays(10).toString(), "M", "Run", "RACE_A")))).isEmpty())
        // behind but projected Sunday form already below the grey zone: no adds
        val sun = fsToday.plusDays(6)
        assertTrue(FitnessPlan.suggestions(fsSnap(-0.5).copy(proj = listOf(Day(sun.toString(), 55.0, 70.0)))).isEmpty())
    }

    @Test fun fitnessTrimsWhenTooFastOrTired() {
        val week = fsWeek() + fsRun("Easy run (double)", 2, 30, 18, 8, hour = 16)
        val cases = listOf(
            fsSnap(7.0, week = week),                       // too fast
            fsSnap(1.0, form = -15.0, week = week),         // behind on Fitness but form below the grey zone: trim anyway
            fsSnap(3.0, form = -15.0, week = week),         // on track but too tired
        )
        for (snap in cases) {
            val sg = FitnessPlan.suggestions(snap)
            assertTrue(sg.isNotEmpty())
            assertTrue("no adds", sg.flatMap { it.changes }.none { it is FitnessPlan.Change.AddDouble })
            assertTrue("no lengthening", sg.flatMap { it.changes }.filterIsInstance<FitnessPlan.Change.Resize>().all { it.toMin < it.fromMin })
            assertTrue(sg.all { it.loadDelta <= 0 })
            assertTrue(sg.any { it.id == "w0-easy-down" })
            assertTrue("applicable ones first, smallest change first", sg.filter { it.applicable }.map { abs(it.loadDelta) }.let { it == it.sorted() })
            sg.firstOrNull { it.id == "w0-skip-double" }?.let { assertFalse("advice only, never deletes", it.applicable) }
        }
        assertEquals(3, FitnessPlan.suggestions(cases[0]).size)
    }

    @Test fun fitnessNextWeekSuggestions() {
        val ahead = listOf(fsRun("Easy run", 8, 50, 30, 21), fsRun("Long run", 13, 120, 110, 22))
        val sg = FitnessPlan.suggestions(fsSnap(-0.5).copy(ahead = ahead))
        assertTrue(sg.any { it.week == 1 })
        assertTrue(sg.filter { it.week == 1 }.flatMap { it.changes }.all { it.date.isAfter(fsToday.plusDays(6)) })
        assertTrue(sg.count { it.week == 1 } <= 3)
    }

    @Test fun fitnessEditSteps() {
        assertEquals("- 60m 61-65%", FitnessPlan.editSteps("- 50m 61-65%", 50, 60, "61-65%"))
        assertEquals("- 40m 61-65%\n\nnote", FitnessPlan.editSteps("- 50m 61-65%\n\nnote", 50, 40, "61-65%"))
        assertEquals("- 20m 61-65%\n- 45m 66-70%\n- 10m 61-65%", FitnessPlan.editSteps("- 20m 61-65%\n- 45m 66-70%", 65, 75, "61-65%"))
        assertEquals("- 20m 61-65%\n- 35m 66-70%", FitnessPlan.editSteps("- 20m 61-65%\n- 45m 66-70%", 65, 55, "61-65%"))
        assertNull("can't take 30 off steps of 10 and 12", FitnessPlan.editSteps("- 10m 61-65%\n- 12m 66-70%", 22, -8, "61-65%"))
        assertEquals("- 60m 61-65%", FitnessPlan.editSteps(null, 50, 60, "61-65%"))
        assertEquals("- 60m 61-65%\n\nEasy jog", FitnessPlan.editSteps("Easy jog", 50, 60, "61-65%"))
    }

    @Test fun fitnessTargetBand() {
        val race = Race(fsToday.plusDays(70).toString(), "Spring Marathon", "Run", "RACE_A")
        val b = FitnessPlan.band(fsSnap(3.0, races = listOf(race)))!!
        assertEquals(fsToday.plusDays(70), b.end)
        assertEquals(fsToday.minusWeeks(12), b.start)
        assertEquals(fsToday.plusDays(56), b.taperStart) // A race: taper starts 14 days out
        assertEquals(55.0 + 3.0 * 2, b.cap, 1e-9)         // 8 weeks = 2 four-week blocks at +3
        assertTrue(b.hi.all { it <= b.cap + 1e-9 })
        assertTrue(b.lo.indices.all { b.lo[it] <= b.hi[it] + 1e-9 })
        // the band rises +2..+4 per 28 days from 12 weeks ago
        val start = b.lo[0]
        assertEquals(start, b.hi[0], 1e-9)
        assertEquals(minOf(start + 2.0 * 3, b.cap), b.lo[84], 1e-9)
        assertEquals(minOf(start + 4.0 * 3, b.cap), b.hi[84], 1e-9)
        assertTrue("band eases in the taper", b.hi.last() < b.hi[b.hi.size - 15])
        assertEquals(b.hi[b.hi.size - 15] * FitnessPlan.TAPER_END_HI, b.hi.last(), 1e-6)
        val none = FitnessPlan.band(fsSnap(3.0))!!
        assertEquals(fsToday.plusWeeks(8), none.end); assertNull(none.race)
        val bRace = Race(fsToday.plusDays(40).toString(), "Half", "Run", "RACE_B")
        assertEquals("Half", FitnessPlan.targetRace(fsSnap(3.0, races = listOf(bRace)))?.name)
        assertEquals("Spring Marathon", FitnessPlan.targetRace(fsSnap(3.0, races = listOf(bRace, race)))?.name)
    }

    @Test fun fitnessReading() {
        val runs = listOf(
            RunMetric(fsToday.minusDays(22).toString(), "Long run", 130 * 60, null, null, null, null),
            RunMetric(fsToday.minusDays(15).toString(), "Long run", 115 * 60, null, null, null, null),
            RunMetric(fsToday.minusDays(2).toString(), "Long run", 100 * 60, null, null, null, null),
        )
        val t = FitnessPlan.reading(fsSnap(0.0, runs = runs)) // +0 a month: every week gained under +0.5
        assertTrue(t, t.contains("4 of the last 4 weeks below the build rate"))
        assertTrue(t, t.contains("long runs down from 2h10 to 1h40"))
        assertTrue(FitnessPlan.reading(fsSnap(3.0)).startsWith("0 of the last 4 weeks below"))
        assertFalse(FitnessPlan.reading(fsSnap(3.0)).contains("long runs"))
    }

    // ---- Power bands (% of CP)
    private fun pwRaw(watts: List<Double>, vel: List<Double>, icuFtp: Double?, name: String = "Tuesday jog"): org.json.JSONObject {
        fun st(type: String, d: List<Number>) = org.json.JSONObject().put("type", type).put("data", org.json.JSONArray(d))
        val a = org.json.JSONObject().put("id", "p1").put("name", name).put("start_date_local", "2026-11-25T07:00:00").put("moving_time", watts.size).put("distance", 5000.0)
        if (icuFtp != null) a.put("icu_ftp", icuFtp)
        return org.json.JSONObject().put("a", a)
            .put("s", org.json.JSONArray().put(st("time", watts.indices.toList())).put(st("watts", watts)).put(st("velocity_smooth", vel)))
    }

    @Test fun powerBandBoundaries() {
        // CP 400 W: edges at 300, 352, 392 and 420 W
        val cases = listOf(299.0 to 0, 300.0 to 1, 351.0 to 1, 352.0 to 2, 391.0 to 2, 392.0 to 3, 420.0 to 3, 421.0 to 4, 0.0 to 0, 600.0 to 4)
        for ((w, band) in cases) assertEquals("$w W", band, Zones.pwBucket(w, 400.0))
        // the same through compute: a constant stream lands wholly in one band, 20 s and 60 m
        for ((w, band) in cases.filter { it.first > 0 }) {
            val r = Zones.compute(pwRaw(List(20) { w }, List(20) { 3.0 }, 400.0), 153.0, null)
            assertTrue(r.pwDone && r.hasPower)
            for (k in 0 until 5) {
                assertEquals("$w W band $k", if (k == band) 20.0 else 0.0, r.pwSec[k], 1e-9)
                assertEquals("$w W band $k m", if (k == band) 60.0 else 0.0, r.pwM[k], 1e-9)
            }
        }
    }

    @Test fun powerBandsSkipStoppedSamples() {
        // 10 s walking (0.8 m/s, under 1.667) then 10 s running; the walking seconds don't count
        val watts = List(20) { 300.0 }
        val vel = List(10) { 0.8 } + List(10) { 3.0 }
        val r = Zones.compute(pwRaw(watts, vel, 400.0), 153.0, null)
        assertEquals(10.0, r.pwSec.sum(), 1e-9)
        assertEquals(30.0, r.pwM.sum(), 1e-9)
        assertEquals(10.0, r.pwSec[Zones.PW_STEADY], 1e-9)
        // exactly 1.667 m/s still counts
        assertEquals(5.0, Zones.compute(pwRaw(List(5) { 300.0 }, List(5) { 1.667 }, 400.0), 153.0, null).pwSec.sum(), 1e-9)
    }

    @Test fun powerBandsUseThreeSecondMean() {
        // a single 600 W spike inside 300 W: raw it would be 1 s Above CP; the 3-s mean (400 W) makes it 3 s of Threshold-or-below
        val watts = List(10) { 300.0 } + listOf(600.0) + List(10) { 300.0 }
        val r = Zones.compute(pwRaw(watts, List(watts.size) { 3.0 }, 400.0), 153.0, null)
        assertEquals(0.0, r.pwSec[Zones.PW_ABOVE], 1e-9)
        assertEquals(3.0, r.pwSec[Zones.PW_THRESHOLD], 1e-9)
        assertEquals(watts.size.toDouble(), r.pwSec.sum(), 1e-9)
    }

    @Test fun powerBandsCpFallback() {
        val watts = List(10) { 350.0 }; val vel = List(10) { 3.0 }
        // no icu_ftp: the fallback CP (400) is used, 350 W = 87.5 % = Steady
        assertEquals(10.0, Zones.compute(pwRaw(watts, vel, null), 153.0, 400.0).pwSec[Zones.PW_STEADY], 1e-9)
        // the activity's own CP wins: CP 350 makes the same watts 100 % = Threshold
        assertEquals(10.0, Zones.compute(pwRaw(watts, vel, 350.0), 153.0, 400.0).pwSec[Zones.PW_THRESHOLD], 1e-9)
        // no CP anywhere: nothing is classified, but the run is marked as done (so it isn't fetched again for nothing)
        val none = Zones.compute(pwRaw(watts, vel, null), 153.0, null)
        assertFalse(none.hasPower); assertTrue(none.pwDone)
        // no watts stream at all
        val noW = Zones.compute(rawOf("Easy", List(10) { it }, List(10) { 120.0 }, List(10) { 3.0 }), 153.0, 400.0)
        assertFalse(noW.hasPower); assertTrue(noW.pwDone)
    }

    @Test fun powerRowsAndTotals() {
        val rows = Zones.powerRows(listOf(10.0, 20.0, 30.0, 40.0, 0.0), listOf(30.0, 60.0, 90.0, 120.0, 0.0))
        assertEquals(listOf("<75%", "75–88%", "88–98%", "98–105%", ">105%"), rows.map { it.label })
        assertEquals(100.0, rows.sumOf { it.pct }, 1e-9)
        assertEquals(30.0, rows[2].pct, 1e-9)
        assertTrue(Zones.powerRows(List(5) { 0.0 }, List(5) { 0.0 }).all { it.pct == 0.0 })
        val a = Zones.Run("a", "2026-11-23", "Easy", 3000, 9000.0, false, false, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
            pwSec = listOf(1.0, 2.0, 3.0, 4.0, 5.0), pwM = listOf(5.0, 4.0, 3.0, 2.0, 1.0), pwDone = true)
        val b = a.copy(id = "b", date = "2026-11-24")
        val t = Zones.total(listOf(a, b), LocalDate.parse("2026-11-23"), LocalDate.parse("2026-11-29"))
        assertEquals(listOf(2.0, 4.0, 6.0, 8.0, 10.0), t.pwSec); assertEquals(listOf(10.0, 8.0, 6.0, 4.0, 2.0), t.pwM)
        assertEquals(listOf(a, b), Zones.fromJson(Zones.toJson(listOf(a, b))))
    }

    @Test fun calendarDailyAndWeeklyAggregation() {
        val hr = listOf(10.0, 20.0, 30.0, 40.0, 50.0, 60.0, 70.0)   // parts: 30 / 30 / 90 / 130
        fun run(id: String, date: String, pw: List<Double>) = Zones.Run(id, date, "Run $id", 3000, 9000.0, false, false, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
            bandSec = hr, bandM = hr, pwSec = pw, pwM = pw, pwDone = true)
        val runs = listOf(
            run("a", "2026-11-23", listOf(1.0, 2.0, 3.0, 4.0, 5.0)),   // Monday
            run("b", "2026-11-23", listOf(1.0, 1.0, 1.0, 1.0, 1.0)),   // second run the same day
            run("c", "2026-11-29", listOf(0.0, 0.0, 10.0, 0.0, 0.0)),  // Sunday of the same week
            run("d", "2026-11-30", listOf(7.0, 0.0, 0.0, 0.0, 0.0)),   // next week
            run("e", "2026-11-25", List(5) { 0.0 }),                   // no power: not in the power calendar
        )
        val h = Zones.daily(runs, false)
        assertEquals(listOf(60.0, 60.0, 180.0, 260.0), h["2026-11-23"])
        assertEquals(setOf("2026-11-23", "2026-11-25", "2026-11-29", "2026-11-30"), h.keys)
        val p = Zones.daily(runs, true)
        assertEquals(listOf(2.0, 3.0, 4.0, 5.0, 6.0), p["2026-11-23"])
        assertFalse(p.containsKey("2026-11-25"))
        // weekly totals: Mon 23 to Sun 29
        val mon = LocalDate.parse("2026-11-23")
        assertEquals(listOf(2.0, 3.0, 14.0, 5.0, 6.0), Zones.sumDays(p, mon, mon.plusDays(6), true))
        assertEquals(listOf(7.0, 0.0, 0.0, 0.0, 0.0), Zones.sumDays(p, mon.plusDays(7), mon.plusDays(13), true))
        assertEquals(4, Zones.sumDays(h, mon, mon.plusDays(6), false).size)
        assertEquals(List(5) { 0.0 }, Zones.sumDays(p, mon.minusDays(7), mon.minusDays(1), true))
        // heart-rate calendar parts and power parts
        assertEquals(listOf(30.0, 30.0, 90.0, 130.0), Zones.calParts(hr, false))
        assertEquals(listOf(1.0, 2.0, 3.0, 4.0, 5.0), Zones.calParts(listOf(1.0, 2.0, 3.0, 4.0, 5.0), true))
    }

    @Test fun zonesCacheMigrationKeepsOldData() {
        val sp = ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE)
        // a v7 cache (no power bands) must still show: no blank screen after the update
        val old = Zones.Run("o", "2026-11-23", "Easy", 3000, 9000.0, false, false, 0.0, 0.0, 0.0, 100.0, 300.0, 0.0, 0.0,
            bandSec = List(7) { 5.0 }, mixSec = List(5) { 2.0 })
        val v7 = Zones.toJson(listOf(old)).replace(Regex(",\"pwSec\":\\[[^\\]]*\\]|,\"pwM\":\\[[^\\]]*\\]|,\"pwDone\":(true|false)"), "")
        assertFalse(v7.contains("pw"))
        sp.edit().remove("zones_v8").putString("zones_v7", v7).commit()
        val got = Prefs.zones(ctx).single()
        assertEquals("o", got.id); assertEquals(List(7) { 5.0 }, got.bandSec)
        assertFalse(got.hasPower); assertFalse(got.pwDone)
        // it has a training mix but no power bands yet, so it is fetched again; a fully computed one is not
        assertFalse(got.complete)
        assertTrue(got.copy(pwDone = true).complete)
        assertFalse(got.copy(pwDone = true, mixSec = List(5) { 0.0 }).complete)
        // saving writes v8 and leaves v7 alone; v8 wins from then on
        Prefs.saveZones(ctx, listOf(got.copy(pwSec = List(5) { 1.0 }, pwDone = true), old.copy(id = "n")))
        assertTrue(sp.getString("zones_v8", null) != null)
        assertEquals(2, Prefs.zones(ctx).size)
        assertTrue(Prefs.zones(ctx).first { it.id == "o" }.hasPower)
    }

    // ================================================================ Gym

    /** A made-up training calendar: SubT Tue, TT Thu, SubT Sat, long run Sun, the rest easy; gym every other day. */
    private fun gymDays(from: LocalDate, n: Int, race: LocalDate? = null): List<Gym.DayIn> = (0 until n).map { i ->
        val d = from.plusDays(i.toLong())
        val run = when {
            d == race -> Gym.RunKind.RACE
            d.dayOfWeek == java.time.DayOfWeek.TUESDAY || d.dayOfWeek == java.time.DayOfWeek.SATURDAY -> Gym.RunKind.SUBT
            d.dayOfWeek == java.time.DayOfWeek.THURSDAY -> Gym.RunKind.TT
            d.dayOfWeek == java.time.DayOfWeek.SUNDAY -> Gym.RunKind.LONG
            else -> Gym.RunKind.EASY
        }
        Gym.DayIn(d, run, hasGym = i % 2 == 0)
    }

    @Test fun gymCompoundPlacementSpacingAndMix() {
        val from = LocalDate.of(2026, 12, 1)
        val days = gymDays(from, 182)
        val plan = Gym.planCompounds(days, emptyMap(), emptyMap(), from, from.plusDays(181))
        val byDate = days.associateBy { it.date }
        assertTrue("about 20 compound days in 6 months, got ${plan.size}", plan.size in 17..23)
        for (d in plan.keys) assertTrue("compound only on SubT / TT / Long days: $d", byDate[d]!!.run.hard)
        val dates = plan.keys.sorted()
        for ((a, b) in dates.zipWithNext()) {
            val gap = java.time.temporal.ChronoUnit.DAYS.between(a, b).toInt()
            assertTrue("gap $gap between $a and $b", gap in 7..12)
        }
        val counts = plan.values.groupingBy { it }.eachCount()
        val n = plan.size
        // the planner picks the lift furthest below its share each time: the mix stays within 5 points of 50/25/15/10
        for (l in Gym.Lift.entries) assertEquals("${l.label} share of $n", l.share * 100, (counts[l] ?: 0) * 100.0 / n, 5.0)
        // no compound in the 3 days before the Thursday TT, so none on Mon / Tue / Wed
        for (d in plan.keys) assertTrue("not before a TT: $d", d.dayOfWeek !in listOf(java.time.DayOfWeek.MONDAY, java.time.DayOfWeek.TUESDAY, java.time.DayOfWeek.WEDNESDAY))
    }

    @Test fun gymNeverOnEasyOrRaceDaysAndRaceMeansTechnique() {
        val from = LocalDate.of(2026, 12, 1)
        val race = LocalDate.of(2026, 12, 12)
        val days = gymDays(from, 60, race)
        val sessions = Gym.planSessions(days, emptyMap(), emptyMap(), from, from.plusDays(59))
        val byDate = days.associateBy { it.date }
        for (s in sessions.values.filter { it.kind == Gym.Kind.COMPOUND }) {
            assertTrue(byDate[s.date]!!.run.hard)
            assertNotEquals(race, s.date)
            val raceClose = (1..10).any { byDate[s.date.plusDays(it.toLong())]?.run == Gym.RunKind.RACE }
            assertEquals("technique exactly when a race is within 10 days after: ${s.date}", raceClose, s.technique)
        }
        // a Saturday squat / deadlift before the Sunday long run is capped at RPE 8
        val sat = Gym.compoundSession(LocalDate.of(2026, 12, 5), Gym.Lift.SQUAT, byDate)
        assertTrue(sat.capRpe8)
        assertFalse(Gym.compoundSession(LocalDate.of(2026, 12, 5), Gym.Lift.BENCH, byDate).capRpe8)
        assertFalse(Gym.compoundSession(LocalDate.of(2026, 12, 1), Gym.Lift.SQUAT, byDate).capRpe8)
    }

    @Test fun gymExistingCompoundsAreKeptAndSpacingContinuesFromThem() {
        val from = LocalDate.of(2026, 12, 1)
        val days = gymDays(from, 90)
        val fixed = mapOf(LocalDate.of(2026, 12, 3) to Gym.Lift.PRESS)
        val plan = Gym.planCompounds(days, fixed, emptyMap(), from, from.plusDays(89))
        assertEquals(Gym.Lift.PRESS, plan[LocalDate.of(2026, 12, 3)])
        assertTrue("nothing within 7 days of the fixed one", plan.keys.none { it != LocalDate.of(2026, 12, 3) && Math.abs(java.time.temporal.ChronoUnit.DAYS.between(it, LocalDate.of(2026, 12, 3))) < 7 })
    }

    @Test fun gymNamesAndLoads() {
        assertEquals("Gym · Isometric", Gym.ISO_NAME)
        assertEquals(listOf("Gym · Compound · Squat", "Gym · Compound · Deadlift", "Gym · Compound · Press", "Gym · Compound · Bench"),
            Gym.Lift.entries.map { it.eventName })
        assertEquals(Gym.Lift.PRESS, Gym.liftOfEventName("Gym · Compound · Press"))
        assertNull(Gym.liftOfEventName("Gym#1"))
        assertEquals(60, Gym.compoundLoad(30))
        assertEquals(30, Gym.medianLoad(listOf(20, 30, 40, 0)))
        assertEquals(35, Gym.medianLoad(listOf(30, 40)))
        val s = Gym.Session(LocalDate.of(2026, 12, 1), Gym.Kind.COMPOUND, Gym.Lift.SQUAT)
        assertEquals(60, Gym.loadFor(s, 30)); assertEquals(30, Gym.loadFor(s.copy(kind = Gym.Kind.ISO), 30))
        assertEquals(Gym.Lift.SQUAT, Gym.liftOfExercise("Squat (Barbell)"))
        assertEquals(Gym.Lift.PRESS, Gym.liftOfExercise("Seated Overhead Press (Barbell)"))
        assertNull(Gym.liftOfExercise("Romanian Deadlift (Barbell)"))
    }

    @Test fun gymDescriptionsAreShortPlainLines() {
        val iso = Gym.isoDescription(Gym.ISO_SLOTS.map { it.defaultLb })
        val day = LocalDate.of(2026, 12, 5)
        val texts = mutableListOf(iso, Gym.isoDescription(emptyList(), setOf(Gym.Body.SHOULDER, Gym.Body.CALF)), Gym.isoDescription(emptyList(), setOf(Gym.Body.KNEE), legOnly = true))
        for (l in Gym.Lift.entries) for (idx in 0..5) for (flags in listOf(false to false, true to false, false to true)) {
            val s = Gym.Session(day, Gym.Kind.COMPOUND, l, technique = flags.first, capRpe8 = flags.second)
            texts += Gym.compoundDescription(s, Gym.workPlan(180.0, idx), idx)
        }
        for (t in texts) for (line in t.lines()) assertTrue("line under 60 chars: '$line' (${line.length})", line.length < 60)
        assertTrue(iso.contains("175 lb (79 kg)"))
        assertFalse("legs only drops the press lines", Gym.isoDescription(emptyList(), setOf(Gym.Body.KNEE), legOnly = true).contains("Chest"))
        val c = Gym.compoundDescription(Gym.Session(day, Gym.Kind.COMPOUND, Gym.Lift.SQUAT), Gym.workPlan(180.0, 0), 0)
        assertTrue(c, c.contains("Back squat 3×5 @ 145 lb (66 kg)"))
        assertTrue(c.lines().first().startsWith("Compound · SQUAT"))
    }

    @Test fun gymUnitsAndHevyKey() {
        assertEquals(220.462, Gym.kgToLb(100.0), 0.01)
        assertEquals(45.4, Gym.lbToKg(100.0), 0.05)
        assertEquals(145.0, Gym.round5(147.4), 0.0); assertEquals(150.0, Gym.round5(147.5), 0.0)
        assertEquals("145 lb (66 kg)", Gym.lbKg(145.0))
        assertEquals("142.5", Gym.n1(142.5)); assertEquals("145", Gym.n1(145.0))
        val k = "123e4567-e89b-12d3-a456-426614174000"
        assertEquals("the Hevy key keeps its hyphens", k, Gym.cleanHevyKey(" $k\n\u200B"))
        assertEquals("the Rainbow key cleaner strips them", k.replace("-", ""), SecureKey.clean(k))
    }

    @Test fun gymTrainingMaxAndProgression() {
        // initial TM is 90% of the best e1RM; references: squat 174, deadlift 208, bench 143, press 96
        for ((e, tm) in listOf(174.0 to 157.5, 208.0 to 187.5, 143.0 to 130.0, 96.0 to 87.5)) assertEquals(tm, Gym.initialTm(e), 2.6)
        assertEquals(200.0 * 0.9, Gym.initialTm(200.0), 1.3)
        // working sets: 3x5 @ 80, 3x4 @ 82.5, 3x3 @ 85, then a single at RPE 8 every 4th time
        val tm = 180.0
        assertEquals("3×5 @ 145 lb", Gym.workPlan(tm, 0).text)
        assertEquals("3×4 @ 150 lb", Gym.workPlan(tm, 1).text)
        assertEquals("3×3 @ 155 lb", Gym.workPlan(tm, 2).text)
        assertTrue(Gym.workPlan(tm, 3).single); assertEquals(180.0, Gym.workPlan(tm, 3).weight, 0.0)
        assertEquals("3×5 @ 145 lb", Gym.workPlan(tm, 4).text)
        assertEquals("technique 2×3 at 85%", 125.0, Gym.techniquePlan(Gym.workPlan(tm, 0)).weight, 0.0)
        // last-set RIR rules
        assertEquals(-2.0, Gym.tmAdjustPct(2, 3, 5, 5, 8.0), 0.0)       // a whole set short
        assertEquals(-5.0, Gym.tmAdjustPct(1, 3, 5, 5, 8.0), 0.0)       // two sets short
        assertEquals(-5.0, Gym.tmAdjustPct(3, 3, 3, 5, 8.0), 0.0)       // two reps short on the last set
        assertEquals(-2.0, Gym.tmAdjustPct(3, 3, 4, 5, 8.0), 0.0)       // one rep short
        assertEquals(-2.0, Gym.tmAdjustPct(3, 3, 5, 5, 9.0), 0.0)       // RIR 1 < target 2
        assertEquals(0.0, Gym.tmAdjustPct(3, 3, 5, 5, 8.0), 0.0)
        assertEquals(0.5, Gym.tmAdjustPct(3, 3, 5, 5, 7.0), 0.0)
        assertEquals(1.0, Gym.tmAdjustPct(3, 3, 5, 5, 6.0), 0.0)
        assertEquals(1.5, Gym.tmAdjustPct(3, 3, 5, 5, 5.0), 0.0)
        assertEquals(2.0, Gym.tmAdjustPct(3, 3, 5, 5, 4.0), 0.0)
        assertEquals(3.0, Gym.tmAdjustPct(3, 3, 5, 5, 3.0), 0.0)
        assertEquals(3.0, Gym.tmAdjustPct(3, 3, 5, 5, 1.0), 0.0)
        assertEquals(0.0, Gym.tmAdjustPct(3, 3, 5, 5, null), 0.0)
    }

    @Test fun gymBackToBestDoublesOnlyGains() {
        assertEquals(2.0, Gym.backToBest(1.0, 170.0, 180.0), 0.0)
        assertEquals(1.0, Gym.backToBest(1.0, 185.0, 180.0), 0.0)
        assertEquals(-2.0, Gym.backToBest(-2.0, 170.0, 180.0), 0.0)
        assertEquals(0.0, Gym.backToBest(0.0, 170.0, 180.0), 0.0)
        // push mode: the training max only goes up. RPE 6 at 145x5 gives e1RM 145/0.762 = 190 -> TM 172.5, above 150
        val st = Gym.TmState(150.0, "2026-11-01", 200.0, 0)
        val sets = listOf(Gym.SetLog("warmup", 95.0, 5, 6.0), Gym.SetLog("normal", 145.0, 5, 6.0), Gym.SetLog("normal", 145.0, 5, 6.0), Gym.SetLog("normal", 145.0, 5, 6.0))
        val (n, note) = Gym.advance(st, "2026-11-20", sets)
        assertEquals(172.5, n.tm, 0.0); assertEquals(1, n.times); assertTrue(note!!, note.contains("up to 172.5"))
        // a bad day (RPE 9.5 at the planned weight) never lowers it
        val (bad, _) = Gym.advance(Gym.TmState(180.0, "2026-11-01", 200.0, 0), "2026-11-20", listOf(Gym.SetLog("normal", 145.0, 5, 9.5), Gym.SetLog("normal", 145.0, 4, 10.0), Gym.SetLog("normal", 145.0, 3, 10.0)))
        assertEquals(180.0, bad.tm, 0.0)
        // a technique / light day changes nothing
        val (tech, _) = Gym.advance(st, "2026-11-20", listOf(Gym.SetLog("normal", 120.0, 3, 6.0), Gym.SetLog("normal", 120.0, 3, 6.0)))
        assertEquals(150.0, tech.tm, 0.0); assertEquals(0, tech.times)
    }

    @Test fun gymE1rmAgreesWithEpleyAndRpeChart() {
        assertEquals(145 * (1 + 5 / 30.0), Gym.e1rm(145.0, 5, null)!!, 0.01)
        assertEquals(145.0 / 0.811, Gym.e1rm(145.0, 5, 8.0)!!, 0.5)
        assertTrue(Gym.e1rm(145.0, 5, 10.0)!! < Gym.e1rm(145.0, 5, 8.0)!!)
        assertNull("over 10 reps is not used", Gym.e1rm(100.0, 12, 8.0))
        assertNull(Gym.e1rm(0.0, 5, 8.0))
        assertEquals(1.0, Gym.pctOf1rm(1, 10.0), 0.001)
    }

    @Test fun gymVerdictShowsAverageAndMaxWithColours() {
        fun s(w: Double, r: Int, rpe: Double?, type: String = "normal") = Gym.SetLog(type, w, r, rpe)
        val warm = listOf(s(95.0, 5, 7.0, "warmup"), s(125.0, 3, 7.0, "warmup"))
        // the mockup: 145 / 145 / 150 at RPE 8 / 8.5 / 8 against 8-10 and 140-150 lb: avg 8.2, max 8.5, avg 146.7, max 150
        val good = Gym.judge(warm + listOf(s(145.0, 5, 8.0), s(145.0, 5, 8.5), s(150.0, 5, 8.0)), Gym.MAIN_LO, Gym.MAIN_HI, 140.0, 150.0, false)
        assertEquals(Gym.Verdict.GREEN, good.verdict)
        assertEquals(8.17, good.avgRpe!!, 0.01); assertEquals(8.5, good.maxRpe!!, 0.0)
        assertEquals(146.67, good.avgW, 0.01); assertEquals(150.0, good.maxW, 0.0)
        assertEquals(3, good.workSets); assertEquals(3, good.onTarget)
        assertEquals("warm-ups are left out of the work-set numbers", true, good.warmupOk)
        // average outside the band: amber
        val easy = Gym.judge(listOf(s(30.0, 10, 6.0), s(30.0, 10, 6.5)), Gym.ACC_LO, Gym.ACC_HI, null, null, false)
        assertEquals(Gym.Verdict.AMBER, easy.verdict)
        // average fine but the max weight is above the range: red
        val heavy = Gym.judge(listOf(s(140.0, 5, 8.0), s(140.0, 5, 8.0), s(165.0, 5, 8.0)), Gym.MAIN_LO, Gym.MAIN_HI, 140.0, 150.0, false)
        assertEquals(Gym.Verdict.RED, heavy.verdict)
        assertTrue(heavy.avgW < 150.0)
        // average fine but one set above 10: red
        val over = Gym.judge(listOf(s(145.0, 5, 8.0), s(145.0, 5, 8.0), s(145.0, 5, 10.5)), Gym.MAIN_LO, Gym.MAIN_HI, null, null, false)
        assertEquals(Gym.Verdict.RED, over.verdict)
        // accessory: avg inside, max a little above 8.5 (but not above 10): amber
        val acc = Gym.judge(listOf(s(30.0, 10, 8.0), s(30.0, 10, 9.0)), Gym.ACC_LO, Gym.ACC_HI, null, null, false)
        assertEquals(Gym.Verdict.AMBER, acc.verdict)
        assertEquals(Gym.Verdict.NONE, Gym.judge(emptyList(), 7.0, 8.5, null, null, false).verdict)
    }

    @Test fun gymIsoHoldsAreOneRepAndNotJudged() {
        fun s(w: Double, r: Int, rpe: Double?) = Gym.SetLog("normal", w, r, rpe)
        val sets = listOf(s(175.0, 12, 8.0), s(175.0, 12, 8.0), s(350.0, 1, 10.0), s(350.0, 1, 10.0))
        val j = Gym.judge(sets, Gym.ACC_LO, Gym.ACC_HI, null, null, excludeOneRep = true)
        assertEquals(2, j.workSets); assertEquals(2, j.holds)
        assertEquals(8.0, j.avgRpe!!, 0.0); assertEquals(175.0, j.maxW, 0.0)
        assertEquals(Gym.Verdict.GREEN, j.verdict)
        // a single on the main lift (every 4th time) is a real work set
        val main = Gym.judge(listOf(s(180.0, 1, 8.0)), Gym.MAIN_LO, Gym.MAIN_HI, null, null, excludeOneRep = false)
        assertEquals(1, main.workSets)
    }

    @Test fun gymDoubleProgressionAndLearnedIncrement() {
        fun s(w: Double, r: Int, rpe: Double?) = Gym.SetLog("normal", w, r, rpe)
        assertEquals(180.0, Gym.nextWeight(listOf(s(175.0, 12, 8.0), s(175.0, 12, 7.5)), 5.0)!!, 0.0)
        assertEquals("RPE 9.5 holds", 175.0, Gym.nextWeight(listOf(s(175.0, 12, 9.5), s(175.0, 12, 8.0)), 5.0)!!, 0.0)
        assertEquals("under 10 reps holds", 175.0, Gym.nextWeight(listOf(s(175.0, 12, 8.0), s(175.0, 9, 8.0)), 5.0)!!, 0.0)
        assertEquals("RPE 9 with full reps holds", 175.0, Gym.nextWeight(listOf(s(175.0, 12, 9.0), s(175.0, 12, 9.0)), 5.0)!!, 0.0)
        assertEquals(35.0, Gym.nextWeight(listOf(s(30.0, 15, 7.0), s(30.0, 15, 7.5)), 5.0, repTarget = 15)!!, 0.0)
        assertEquals(5.0, Gym.learnIncrement(emptyList()), 0.0)
        assertEquals(2.5, Gym.learnIncrement(listOf(20.0, 22.5, 25.0, 30.0)), 0.0)
        assertEquals(10.0, Gym.learnIncrement(listOf(100.0, 110.0, 130.0)), 0.0)
    }

    @Test fun gymStreakNeedsThreeSessionsAWeek() {
        val mon = LocalDate.of(2026, 11, 23)       // a Monday
        fun week(k: Int, n: Int) = (0 until n).map { mon.minusWeeks(k.toLong()).plusDays(it.toLong()) }
        val dates = week(0, 3) + week(1, 3) + week(2, 2) + week(3, 4)
        assertEquals(2, Gym.streakWeeks(dates, mon.plusDays(4)))
        // this week not at 3 yet: the streak counts back from last week
        assertEquals(2, Gym.streakWeeks(week(0, 1) + week(1, 3) + week(2, 3), mon.plusDays(2)))
        assertEquals(0, Gym.streakWeeks(week(0, 2), mon.plusDays(2)))
        assertEquals("Gym 3 / 3 ✓ · streak 2 wk 🔥", Gym.streakText(3, 2))
        assertEquals("Gym 1 / 3 this week · 2 more for the streak · streak 2 wk 🔥", Gym.streakText(1, 2))
        assertEquals("Gym 0 / 3 this week · 3 more for the streak", Gym.streakText(0, 0))
        assertFalse(Gym.streakText(1, 0).contains("🔥"))
    }

    @Test fun gymStandardsAndPath() {
        val bw = 183.0
        assertEquals(183.0, Gym.standardsLb(Gym.Lift.SQUAT, bw).first, 0.01)
        assertEquals(274.5, Gym.standardsLb(Gym.Lift.SQUAT, bw).second, 0.01)
        assertEquals(410.0, Gym.standardsLb(Gym.Lift.DEADLIFT, bw).third, 2.0)
        assertEquals("Below novice", Gym.levelOf(174.0, Gym.Lift.SQUAT, bw))
        assertEquals("Novice", Gym.levelOf(200.0, Gym.Lift.SQUAT, bw))
        assertEquals("Intermediate", Gym.nextMilestone(200.0, Gym.Lift.SQUAT, bw)!!.first.let { if (it == "Intermediate") "Intermediate" else it })
        assertNull(Gym.nextMilestone(400.0, Gym.Lift.SQUAT, bw))
        val clear = Gym.path(Gym.Lift.SQUAT, 174.0, 145.0, 1.7, repeats = false, months = 6)
        val repeat = Gym.path(Gym.Lift.SQUAT, 174.0, 145.0, 1.7, repeats = true, months = 6)
        assertEquals(145.0, clear.first().working, 0.0)
        assertTrue(clear.last().working > repeat.last().working)
        assertTrue(clear.zipWithNext().all { (a, b) -> b.e1rm >= a.e1rm })
        assertEquals("deadlift steps 10 lb below 200", 10.0, Gym.stepLb(Gym.Lift.DEADLIFT, 175.0), 0.0)
        assertEquals(5.0, Gym.stepLb(Gym.Lift.SQUAT, 145.0), 0.0)
        val m = Gym.monthsTo(Gym.Lift.SQUAT, 174.0, 145.0, 1.7, false, 200.0)
        assertNotNull(m); assertNull(Gym.monthsTo(Gym.Lift.BENCH, 143.0, 120.0, 0.3, true, 275.0, 12))
    }

    @Test fun gymFeelAndFatigueSuggestions() {
        val d = LocalDate.of(2026, 12, 1)
        val squat = Gym.Session(d, Gym.Kind.COMPOUND, Gym.Lift.SQUAT)
        assertEquals(Gym.Kind.ISO, Gym.afterFeel(squat, Gym.Body.KNEE).kind)
        assertTrue(Gym.legOnly(Gym.afterFeel(squat, Gym.Body.KNEE)))
        assertEquals(Gym.Kind.ISO, Gym.afterFeel(squat, Gym.Body.BACK).kind)
        assertEquals(Gym.Kind.COMPOUND, Gym.afterFeel(squat, Gym.Body.SHOULDER).kind)
        assertEquals(Gym.Kind.ISO, Gym.afterFeel(Gym.Session(d, Gym.Kind.COMPOUND, Gym.Lift.BENCH), Gym.Body.SHOULDER).kind)
        val calf = Gym.afterFeel(squat, Gym.Body.CALF)
        assertEquals(Gym.Kind.COMPOUND, calf.kind)
        assertFalse(Gym.compoundDescription(calf, Gym.workPlan(180.0, 0), 0).contains("calf"))
        assertNull(Gym.fatigueReason(-5.0, 60.0, 62.0))
        assertEquals("Form -14, HRV low", Gym.fatigueReason(-14.0, 50.0, 62.0))
        // Thursday deadlift, long run Sunday: tired -> three options, the move goes to a later hard day
        val days = gymDays(LocalDate.of(2026, 12, 1), 40)
        val thu = LocalDate.of(2026, 12, 10)
        val plan = Gym.planSessions(days, mapOf(thu to Gym.Lift.DEADLIFT), emptyMap(), LocalDate.of(2026, 12, 8), LocalDate.of(2027, 1, 5))
        val sug = Gym.fatigueSuggestion(days, plan, LocalDate.of(2026, 12, 9), "Form -14, HRV low")
        assertNotNull(sug); assertEquals(3, sug!!.options.size)
        assertTrue(sug.options[0].edits.any { it.session.kind == Gym.Kind.ISO && it.date == thu })
        assertTrue(sug.options[1].edits.single().session.technique)
        assertNull(Gym.fatigueSuggestion(days, plan, LocalDate.of(2026, 12, 9), null))
        // a missed compound day: the next hard day takes that lift
        val missed = Gym.missedSuggestion(days, plan, LocalDate.of(2026, 12, 12), emptySet())
        assertNotNull(missed); assertEquals(Gym.Lift.DEADLIFT, missed!!.options.single().edits.single().session.lift)
        assertNull(Gym.missedSuggestion(days, plan, LocalDate.of(2026, 12, 12), setOf(thu)))
    }

    @Test fun gymHevyParsingAndUnits() {
        val json = org.json.JSONObject("""{"id":"w1","title":"Compound","start_time":"2026-11-24T17:31:00+00:00","end_time":"2026-11-24T18:00:00Z",
            "exercises":[{"title":"Squat (Barbell)","exercise_template_id":"t1","sets":[{"type":"warmup","weight_kg":43,"reps":5,"rpe":6.5},
            {"type":"normal","weight_kg":65.8,"reps":5,"rpe":8,"duration_seconds":null}]}]}""")
        val w = HevyParse.workout(json)
        assertEquals(Gym.Lift.SQUAT, w.lift)
        val sets = w.exercises.single().logs
        assertTrue(sets[0].warmup); assertEquals(145.06, sets[1].weightLb, 0.05); assertEquals(8.0, sets[1].rpe!!, 0.0)
        assertNotNull(w.start); assertNotNull(w.end)
        assertEquals("Hevy keys keep hyphens in the header value", "a-b", Gym.cleanHevyKey("a-b"))
    }

    @Test fun gymMissingRpeIsAssumedSeven() {
        val st = Gym.TmState(180.0, "2026-11-01", 200.0, 0)
        val sets = listOf(Gym.SetLog("normal", 145.0, 5, null), Gym.SetLog("normal", 145.0, 5, null), Gym.SetLog("normal", 145.0, 5, null))
        assertTrue(sets.all { it.rpeAssumed }); assertEquals(7.0, sets[0].rpe, 0.0)
        val (n, _) = Gym.advance(st, "2026-11-20", sets)
        // no RPE logged: all planned reps (3x5 @ 145) done -> +5 lb on the training max, the assumed 7 is not used
        assertEquals(185.0, n.tm, 0.0)
        val j = Gym.judge(sets, Gym.MAIN_LO, Gym.MAIN_HI, 140.0, 150.0, false)
        assertEquals(7.0, j.avgRpe!!, 0.0); assertEquals(7.0, j.maxRpe!!, 0.0); assertTrue(j.anyAssumed)
        assertEquals("7 is below the main-lift band", Gym.Verdict.AMBER, j.verdict)
        val acc = Gym.judge(sets, Gym.ACC_LO, Gym.ACC_HI, null, null, false)
        assertEquals("7 is inside the accessory band", Gym.Verdict.GREEN, acc.verdict)
        val logged = Gym.judge(listOf(Gym.SetLog("normal", 145.0, 5, 8.0)), Gym.MAIN_LO, Gym.MAIN_HI, 140.0, 150.0, false)
        assertFalse(logged.anyAssumed)
        // progression: a missing RPE is 7, so full reps still progress
        assertEquals(180.0, Gym.nextWeight(listOf(Gym.SetLog("normal", 175.0, 12, null), Gym.SetLog("normal", 175.0, 12, null)), 5.0)!!, 0.0)
        // holds are 1 rep at a lower weight than the work sets: still holds, not judged
        val iso = Gym.judge(listOf(Gym.SetLog("normal", 175.0, 8, null), Gym.SetLog("normal", 125.0, 1, null)), Gym.ACC_LO, Gym.ACC_HI, null, null, true)
        assertEquals(1, iso.holds); assertEquals(175.0, iso.maxW, 0.0)
    }

    @Test fun weekOutlookOnTrackAtRiskAndFix() {
        val mon = java.time.LocalDate.of(2026, 11, 23)
        val rules = WeekOutlook.Rules(floor = 45.0, fatMin = 0.8, tolPct = 15)
        fun days(n: Int, ctl: Double, atl: Double) = (0 until n).map { Day(mon.plusDays(it.toLong()).toString(), ctl, atl) }
        // Balanced: Form −2, two more days at about the current load
        val ok = WeekOutlook.judge(days(5, 50.0, 52.0), 50.0, 52.0,
            listOf(WeekOutlook.Left(mon.plusDays(5), 52.0, false), WeekOutlook.Left(mon.plusDays(6), 52.0, true)), 0, 0, rules, 0.75)!!
        assertEquals(WeekOutlook.State.ON_TRACK, ok.state)
        // Slightly too fresh at the end: nothing planned Sat, long run Sun → adding easy minutes on Saturday saves it
        val fresh = WeekOutlook.judge(days(5, 50.0, 48.0), 50.0, 48.0,
            listOf(WeekOutlook.Left(mon.plusDays(5), 0.0, false), WeekOutlook.Left(mon.plusDays(6), 0.0, true)), 0, 0, rules, 0.75)!!
        assertNotEquals(WeekOutlook.State.ON_TRACK, fresh.state)
        assertTrue(fresh.why!!.contains("too fresh") || fresh.why!!.contains("too little"))
        if (fresh.state == WeekOutlook.State.AT_RISK && fresh.fix!!.adds.isEmpty()) {
            assertEquals(mon.plusDays(5), fresh.fix!!.addDate)   // an easy run never goes on the long-run day
            assertTrue(fresh.fix!!.addMinutes in 20..90)
        }
        // when running can't fix it, a walk or hike may go on any day (not race day)
        if (fresh.fix?.adds?.isNotEmpty() == true) assertTrue(fresh.fix!!.text.startsWith("Walk") || fresh.fix!!.text.startsWith("Hike"))
        // Too tired: big loads left → the fix eases a day, never adds
        val tired = WeekOutlook.judge(days(5, 50.0, 58.0), 50.0, 58.0,
            listOf(WeekOutlook.Left(mon.plusDays(5), 120.0, false), WeekOutlook.Left(mon.plusDays(6), 40.0, false)), 0, 0, rules, 0.75)!!
        assertNotEquals(WeekOutlook.State.ON_TRACK, tired.state)
        tired.fix?.let { assertNull(it.addDate); assertTrue(it.text.contains("easy") || it.text.contains("Rest")) }
        // Run on plan (load within tolerance) passes even when Form is off
        val plan = WeekOutlook.judge(days(5, 50.0, 48.0), 50.0, 48.0,
            listOf(WeekOutlook.Left(mon.plusDays(5), 100.0, false)), 400, 300, rules, 0.75)!!
        assertEquals(WeekOutlook.State.ON_TRACK, plan.state)
    }

    @Test fun gymLinkFixesHevyPlaceholderActivity() {
        val zone = java.time.ZoneId.of("America/New_York")
        val d = "2026-11-28"
        // Today's real case: Hevy "Isos+" 17:39–18:20 local, intervals got "Intervals.icu Activity", no type, 0 s, no load
        val h = HevyWorkout("h1", "Isos+", java.time.Instant.parse("2026-11-28T22:39:29Z"), java.time.Instant.parse("2026-11-28T23:20:29Z"), listOf(
            HevyExercise("Leg Extension (Machine)", "t1", listOf(HevySet("normal", 79.4, 10, 9.0, null), HevySet("normal", 79.4, 8, 9.0, null))),
            HevyExercise("Seated Leg Curl (Machine)", "t2", listOf(HevySet("normal", 79.4, 12, 7.0, null), HevySet("normal", 79.4, 12, 8.0, null), HevySet("normal", 56.7, 1, null, null))),
            HevyExercise("Seated Calf Raise", "t3", listOf(HevySet("normal", 38.6, 10, null, null))),
            HevyExercise("Bench Press (Barbell)", "t4", listOf(HevySet("normal", 61.2, 3, 8.5, null), HevySet("normal", 61.2, 5, 9.0, null)))))
        val act = Workout("Intervals.icu Activity", "", 0, 0, 0.0, WorkoutStatus.DONE, date = d, activityId = "21159756823", startLocal = "2026-11-28T17:39:29")
        val run = Workout("10'x3 SubT Repeats", "Run", 4388, 68, 11150.0, WorkoutStatus.DONE, date = d, activityId = "i215874417", eventId = 152918418L)
        val plan = Workout("GYM #1", "WeightTraining", 1200, 5, 0.0, WorkoutStatus.PLANNED, date = d, eventId = 136501241L)
        val fixes = GymLink.plan(listOf(act, run), listOf(plan), listOf(h), emptySet(), zone)
        assertEquals(1, fixes.size)
        val f = fixes[0]
        assertEquals("21159756823", f.activityId)
        assertEquals("Gym · Compound · Bench", f.name)          // Hevy logged bench work sets: named after the lift whatever the plan said; its load is the planned event's
        assertEquals("WeightTraining", f.type)
        assertEquals(41 * 60, f.seconds)
        assertEquals("the planned event's load, not an assumed 10", 5, f.load)
        assertEquals(136501241L, f.pairEventId)
        assertTrue(f.description!!.contains("Bench Press (Barbell): 135 lb ×3/5"))
        assertTrue(f.description!!.contains("1 hold"))
        // Already handled → nothing; a compound plan day → the plan's load and the compound name
        assertTrue(GymLink.plan(listOf(act), listOf(plan), listOf(h), setOf("21159756823"), zone).isEmpty())
        val cPlan = plan.copy(name = "Gym · Compound · Bench")
        val c = GymLink.plan(listOf(act), listOf(cPlan), listOf(h), emptySet(), zone).single()
        assertEquals(5, c.load); assertEquals("Gym · Compound · Bench", c.name)
        // A properly named activity with load keeps its name, load and description
        val named = act.copy(name = "Evening lift", type = "WeightTraining", seconds = 2400, load = 20)
        val n = GymLink.plan(listOf(named), listOf(plan), listOf(h), emptySet(), zone).single()
        assertNull(n.name); assertNull(n.load); assertNull(n.description); assertEquals(136501241L, n.pairEventId)
        // Only one gym activity per day
        assertEquals(1, GymLink.plan(listOf(act, act.copy(activityId = "x2")), listOf(plan), listOf(h), emptySet(), zone).size)
    }

    @Test fun gymLinkKeepsGarminSessionAndRemovesHevyPlaceholder() {
        val zone = java.time.ZoneId.of("America/New_York")
        val d = "2026-11-28"
        val h = HevyWorkout("h1", "Isos+", java.time.Instant.parse("2026-11-28T22:39:29Z"), java.time.Instant.parse("2026-11-28T23:20:29Z"), listOf(
            HevyExercise("Bench Press (Barbell)", "t4", listOf(HevySet("normal", 61.2, 3, 8.5, null), HevySet("normal", 61.2, 5, 9.0, null)))))
        val placeholder = Workout("Intervals.icu Activity", "", 0, 0, 0.0, WorkoutStatus.DONE, date = d, activityId = "hevy1", startLocal = "2026-11-28T17:39:29")
        val garmin = Workout("Strength", "WeightTraining", 2700, 37, 0.0, WorkoutStatus.DONE, date = d, activityId = "garmin1", startLocal = "2026-11-28T17:35:00")
        val plan = Workout("GYM #1", "WeightTraining", 1200, 5, 0.0, WorkoutStatus.PLANNED, date = d, eventId = 136501241L)
        val f = GymLink.plan(listOf(placeholder, garmin), listOf(plan), listOf(h), emptySet(), zone).single()
        assertEquals("garmin1", f.activityId)
        assertEquals(listOf("hevy1"), f.deleteIds)
        assertEquals(136501241L, f.pairEventId)
        assertNull("the Garmin load is never overwritten", f.load)
        assertNull(f.seconds); assertNull(f.type)
        assertTrue(f.description!!.contains("Bench Press (Barbell)"))
        assertFalse(f.body().has("icu_training_load"))
        // A description already on the Garmin activity stays
        val described = GymLink.plan(listOf(placeholder, garmin.copy(hasDescription = true)), listOf(plan), listOf(h), emptySet(), zone).single()
        assertNull(described.description); assertEquals(listOf("hevy1"), described.deleteIds)
        // Even a zero Garmin load is left alone
        assertNull(GymLink.plan(listOf(placeholder, garmin.copy(load = 0)), listOf(plan), listOf(h), emptySet(), zone).single().load)
        // No Garmin activity: the placeholder is fixed as before, nothing deleted
        assertTrue(GymLink.plan(listOf(placeholder), listOf(plan), listOf(h), emptySet(), zone).single().deleteIds.isEmpty())
        // A placeholder with load is not a placeholder, so nothing is deleted
        assertTrue(GymLink.plan(listOf(placeholder.copy(load = 5), garmin), listOf(plan), listOf(h), emptySet(), zone).all { it.deleteIds.isEmpty() })
    }

    @Test fun historyFillRules() {
        fun f(type: String, name: String, date: String, load: Int?) = HistoryFill.loadFor(type, name, LocalDate.parse(date), load)
        // strength by year
        assertEquals(5, f("WeightTraining", "Gym", "2024-01-01", 0))
        assertEquals(5, f("WeightTraining", "Gym", "2026-11-01", null))
        assertEquals(20, f("WeightTraining", "Gym", "2023-12-31", 0))
        assertEquals(20, f("Workout", "", "2021-01-01", null))
        assertEquals(15, f("Crossfit", "x", "2020-12-31", 0))
        for (t in listOf("HIIT", "Elliptical", "StairStepper", "Rowing", "Other", "")) assertEquals(t, 5, f(t, "", "2025-05-05", 0))
        // name rule on other types
        assertEquals(5, f("Kayaking", "Hevy workout", "2025-05-05", 0))
        assertEquals(20, f("Kayaking", "Isos+", "2022-05-05", 0))
        assertNull(f("Kayaking", "Evening paddle", "2022-05-05", 0))
        // yoga, swim
        assertEquals(6, f("Yoga", "", "2019-01-01", 0)); assertEquals(6, f("Pilates", "", "2025-01-01", null))
        assertEquals(5, f("Swim", "", "2019-01-01", 0)); assertEquals(5, f("OpenWaterSwim", "", "2025-01-01", 0))
        // never: runs, rides, bikes, walks, hikes (even named gym)
        for (t in listOf("Run", "TrailRun", "VirtualRun", "Ride", "VirtualRide", "MountainBikeRide", "GravelRide", "EBikeRide", "Walk", "Hike"))
            assertNull(t, f(t, "gym", "2022-01-01", 0))
        // has a load: left alone
        assertNull(f("WeightTraining", "Gym", "2024-01-01", 12))
        assertNull(f("Yoga", "", "2024-01-01", 1))
        // plan: skips undone, no duplicates, lists per year/type
        val rows = listOf(IcuApi.ActRow("a", "WeightTraining", "Gym", "2024-02-02", 0), IcuApi.ActRow("b", "Yoga", "", "2024-03-03", null),
            IcuApi.ActRow("c", "Run", "Run", "2024-03-04", 0), IcuApi.ActRow("d", "WeightTraining", "Gym", "2022-02-02", null))
        val c = HistoryFill.plan(rows, skip = setOf("d"))
        assertEquals(listOf("a", "b"), c.map { it.row.id })
        val plan = HistoryFill.Plan(HistoryFill.plan(rows))
        assertEquals(3, plan.count)
        assertEquals(mapOf("2022" to mapOf("WeightTraining" to 1), "2024" to mapOf("WeightTraining" to 1, "Yoga" to 1)), plan.counts())
        assertTrue(plan.lines().first().startsWith("2022: WeightTraining ×1 → 20"))
    }

    @Test fun runRatingLineAndDescriptionMerge() {
        val det = WorkoutDetail.fromRaw(Fixture.workoutRaw(), null)
        val line = RunRating.line(det)!!
        assertTrue(line, Regex("^(SubT repeats|Reps) \\d/4 in 90–95% · avg \\d+ W · avg HR \\d+ · rated by Training Today$").matches(line))
        // appended below an existing description, separator line first
        val once = RunRating.merge("Felt good", line)
        assertEquals("Felt good\n\n${RunRating.SEP}\n$line", once)
        assertEquals("${RunRating.SEP}\n$line", RunRating.merge(null, line))
        // a later update replaces only that section; text before and after stays
        val later = RunRating.merge(once + "\n\nNote after", "SubT repeats 3/3 in 88–92% · rated by Training Today")
        assertEquals("Felt good\n\n${RunRating.SEP}\nSubT repeats 3/3 in 88–92% · rated by Training Today\n\nNote after", later)
        assertEquals(1, Regex(RunRating.SEP).findAll(later).count())
        // same line again changes nothing
        assertEquals(once, RunRating.merge(once, line))
    }

    @Test fun fixLogRecordsDescribesAndUndoes() {
        val before = org.json.JSONObject().put("name", JSONObject.NULL).put("icu_training_load", 0).put("paired_event_id", JSONObject.NULL).put("moving_time", 0)
        val after = org.json.JSONObject().put("name", "Gym · Isometric").put("icu_training_load", 5).put("paired_event_id", 77L).put("moving_time", 2460)
        val r = FixLog.Rec("x1", 1L, "2026-11-28", FixLog.Why.GYM_FIX, FixLog.Kind.ACTIVITY, "act9", "Gym", before, after)
        val text = FixLog.describe(r)
        assertTrue(text, text.contains("name none → Gym · Isometric") && text.contains("load 0 → 5") && text.contains("time 0 min → 41 min") && text.contains("pairing not paired → paired with plan"))
        // Undo body puts back the previous values: nulls where there was nothing (unpair), zero load
        val u = FixLog.undoBody(r)
        assertTrue(u.isNull("name")); assertEquals(0, u.getInt("icu_training_load")); assertTrue(u.isNull("paired_event_id")); assertEquals(0, FixLog.undoBody(r, zeroPair = true).getInt("paired_event_id"))
        // survives storage; newest first; undone marks stick
        FixLog.add(ctx, r)
        FixLog.add(ctx, FixLog.Rec("x2", 2L, "2026-11-29", FixLog.Why.DUPLICATE, FixLog.Kind.ACTIVITY_DELETED, "hevy1", "Placeholder", before, null))
        val all = FixLog.newestFirst(ctx)
        assertEquals(listOf("x2", "x1"), all.map { it.id })
        assertTrue(all[0].cannotUndo); assertFalse(all[0].undoable); assertTrue(FixLog.describe(all[0]).contains("can't be undone"))
        assertTrue(all[1].undoable)
        assertEquals("act9", FixLog.newestFirst(ctx)[1].target)
        FixLog.markUndone(ctx, setOf("x1"))
        assertTrue(FixLog.newestFirst(ctx)[1].undone); assertFalse(FixLog.newestFirst(ctx)[1].undoable)
        assertEquals(setOf("act9"), FixLog.undoneTargets(ctx))
        // cap: the oldest drop first
        val many = (1..2105).map { FixLog.Rec("m$it", it.toLong(), "2026-01-01", FixLog.Why.OTHER, FixLog.Kind.NOTE, "", "n$it", null, null) }
        val kept = FixLog.trim(many)
        assertEquals(FixLog.CAP, kept.size); assertEquals("m106", kept.first().id); assertEquals("m2105", kept.last().id)
        // notes (e.g. Hevy lines) go through addHistory and show in the short history
        GymStore.addHistory(ctx, "Hevy: logged a routine")
        assertTrue(GymStore.history(ctx, 1).single().contains("Hevy: logged a routine"))
    }

    @Test fun yearsAggregatesMatchTheBundledShape() {
        val rows = listOf(
            YearsData.Row("2025-12-30", 50.0, 60.0, 40.0), YearsData.Row("2025-12-31", 52.0, 58.0, 10.0),
            YearsData.Row("2026-01-01", 51.0, 50.0, 0.0), YearsData.Row("2026-01-02", 53.0, 55.0, 60.0), YearsData.Row("2026-02-01", 55.0, 50.0, 30.0))
        val d = YearsData.aggregate(rows)
        assertEquals(listOf(2025, 2026), d.years.map { it.year })
        val y25 = d.years[0]
        assertEquals(2, y25.days); assertEquals(25.0, y25.avgLoad, 1e-9); assertEquals(50, y25.totalLoad); assertEquals(51.0, y25.avgCtl, 1e-9)
        assertEquals(52.0, y25.peakCtl, 1e-9); assertEquals(59.0, y25.avgAtl, 1e-9); assertEquals(-8.0, y25.avgForm, 1e-9); assertEquals(52.0, y25.endCtl, 1e-9)
        assertEquals(listOf("2025-12", "2026-01", "2026-02"), d.months.map { it.month })
        assertEquals(30.0, d.months[1].avgLoad, 1e-9); assertEquals(52.0, d.months[1].avgCtl, 1e-9); assertEquals(-0.5, d.months[1].avgForm, 1e-9)
        // JSON round trip keeps the numbers and the update date
        val back = YearsData.parse(YearsData.toJson(d, "2026-12-01").toString())
        assertEquals(d.years, back.years); assertEquals(d.months, back.months); assertEquals("2026-12-01", back.updated)
        // the bundled snapshot loads, and a cached refresh wins over it
        ctx.filesDir.resolve("years_cache.json").delete()
        val bundled = YearsData.load(ctx)!!
        assertEquals(2016, bundled.years.first().year); assertEquals(2026, bundled.years.last().year); assertNull(bundled.updated)
        assertEquals(12, bundled.monthsOf(2025).size)
        ctx.filesDir.resolve("years_cache.json").writeText(YearsData.toJson(d, "2026-12-01").toString())
        assertEquals("2026-12-01", YearsData.load(ctx)!!.updated)
        ctx.filesDir.resolve("years_cache.json").delete()
    }

    @Test fun historyFillSkipsCopiesOfLoadedSessions() {
        fun row(id: String, type: String, name: String, start: String, load: Int?) = IcuApi.ActRow(id, type, name, start.take(10), load, start)
        // Real 2024-01-22: Garmin "Strength" loaded 34 at 10:18, MyFitnessPal copy at 10:17 with no load → skipped
        val day = listOf(row("g", "WeightTraining", "Strength", "2024-01-22T10:18:00", 34),
            row("m", "Workout", "Strength training (weight lifting, weight training) - MyFitnessPal", "2024-01-22T10:17:00", null),
            row("w", "Walk", "Town A Walking", "2024-01-22T12:12:00", 17))
        assertTrue(HistoryFill.plan(day).isEmpty())
        // A lone 2026 Hevy session with no load still gets filled
        val lone = listOf(row("h", "WeightTraining", "Quick Full Body (Hevy)", "2026-04-10T23:27:00", null))
        assertEquals(5, HistoryFill.plan(lone).single().newLoad)
        // A run nearby with load doesn't make a gym entry a duplicate (2017 badminton after a morning run)
        val run = listOf(row("r", "Run", "Mico Layout Running", "2017-05-15T05:45:00", 97),
            row("s", "Workout", "Strength training - MyFitnessPal", "2017-05-15T08:30:00", null))
        assertEquals(15, HistoryFill.plan(run).single().newLoad)
    }

    @Test fun hevyGapsListsOnlyDaysWithoutGymActivity() {
        val z = java.time.ZoneId.of("Asia/Kolkata")
        fun hw(start: String, title: String, ex: String = "Squat (Barbell)") = HevyWorkout(title, title, java.time.Instant.parse(start),
            java.time.Instant.parse(start).plusSeconds(3000), listOf(HevyExercise(ex, "t", listOf(HevySet("normal", 50.0, 10, null, null)))))
        val hevy = listOf(hw("2022-02-05T11:29:08Z", "Afternoon workout"), hw("2022-02-06T08:53:26Z", "Leg day"), hw("2022-01-23T12:27:59Z", "Running", "Running"))
        val rows = listOf(IcuApi.ActRow("a", "Other", "Bengaluru Cardio", "2022-02-05", 29), IcuApi.ActRow("b", "Walk", "Walking", "2022-02-06", 5))
        val gaps = HevyGaps.find(hevy, rows, z)
        assertEquals(1, gaps.size)                       // 5 Feb matched by the Garmin "Cardio"; the Running entry isn't gym
        assertEquals(java.time.LocalDate.of(2022, 2, 6), gaps[0].date)
        assertEquals(50, gaps[0].minutes)
    }

    // ---- Planned targets missing (cached workout without its event)
    @Test fun cachedWorkoutWithoutPlannedEventIsRefetched() {
        val now = 10_000_000_000L
        fun raw(paired: Boolean, ts: Long, withEvent: Boolean = false): JSONObject {
            val a = JSONObject().put("id", "i1").put("type", "Run").put("start_date_local", "2026-11-28T07:00:00")
            if (paired) a.put("paired_event_id", 152918418L)
            val r = JSONObject().put("a", a).put("ts", ts)
            if (withEvent) r.put("e", JSONObject().put("id", 1))
            return r
        }
        assertTrue("activity now has a paired event: look again even if just fetched", WorkoutDetail.needsEventRefetch(raw(true, now - 1000), now))
        assertFalse("event already cached", WorkoutDetail.needsEventRefetch(raw(true, 0, withEvent = true), now))
        assertFalse("unpaired and fetched a minute ago", WorkoutDetail.needsEventRefetch(raw(false, now - 60_000), now))
        assertTrue("unpaired, cache older than the retry time", WorkoutDetail.needsEventRefetch(raw(false, now - WorkoutDetail.EVENT_RETRY_MS - 1), now))
        assertTrue("no timestamp (old cache)", WorkoutDetail.needsEventRefetch(raw(false, 0), now))
        assertTrue("manual refresh always looks", WorkoutDetail.needsEventRefetch(raw(false, now), now, force = true))
    }

    @Test fun unpairedRunUsesSameDayPlannedWorkoutOfSameSport() {
        val act = JSONObject().put("id", "i9").put("type", "Run").put("start_date_local", "2026-11-28T07:10:00")
        fun ev(id: Int, type: String, start: String, paired: String? = null): JSONObject {
            val e = JSONObject().put("id", id).put("category", "WORKOUT").put("type", type).put("start_date_local", start)
            if (paired != null) e.put("paired_activity_id", paired)
            return e
        }
        val events = listOf(
            ev(1, "WeightTraining", "2026-11-28T07:00:00"),
            ev(2, "Run", "2026-11-28T18:00:00"),
            ev(3, "Run", "2026-11-28T07:00:00"),
            ev(4, "Run", "2026-11-28T07:05:00", paired = "i77"),
            ev(5, "Run", "2026-11-29T07:10:00"),
        )
        assertEquals(3, WorkoutDetail.pickSameDayEvent(act, events)!!.getInt("id"))
        assertNull(WorkoutDetail.pickSameDayEvent(act, events.filter { it.getInt("id") in setOf(1, 4, 5) }))
    }

    @Test fun stepsUnderSixtyPercentOfCpAreRecoveryWithoutTargets() {
        assertEquals(WorkoutDetail.Kind.RECOVERY, WorkoutDetail.noTargetKind("WORK", 150.0, 300.0))
        assertEquals(WorkoutDetail.Kind.WORK, WorkoutDetail.noTargetKind("WORK", 285.0, 300.0))
        assertEquals(WorkoutDetail.Kind.WORK, WorkoutDetail.noTargetKind("WORK", null, 300.0))
        assertEquals(WorkoutDetail.Kind.RECOVERY, WorkoutDetail.noTargetKind("RECOVERY", 250.0, 300.0))
    }

    // ---- Step cut short keeps its band (Sunday long run)
    @Test fun lapEndedEarlyStillTakesItsPlannedBand() {
        val ftp = 300.0
        fun p(kind: WorkoutDetail.Kind, sec: Int, lo: Double?, hi: Double?) = WorkoutDetail.Plan(kind, sec, 0.0, lo?.let { it / 100 * ftp }, hi?.let { it / 100 * ftp }, 0, 1)
        val plan = listOf(
            p(WorkoutDetail.Kind.WARMUP, 600, null, null),
            p(WorkoutDetail.Kind.WORK, 3600, 64.0, 67.0),
            p(WorkoutDetail.Kind.WORK, 3600, 67.0, 70.0),
            p(WorkoutDetail.Kind.COOLDOWN, 600, null, null),
        )
        // done 10:01 / 37:11 / 28:27 / 6:03
        val laps = listOf(601.0, 2231.0, 1707.0, 363.0).map { it to 0.0 }
        val m = WorkoutDetail.align(plan, laps)
        assertSame(plan[1], m[1])
        assertSame("28:27 lap gets the 67-70% band", plan[2], m[2])
        assertEquals(0.67 * ftp, m[2]!!.loW!!, 0.01); assertEquals(0.70 * ftp, m[2]!!.hiW!!, 0.01)
        assertSame(plan[3], m[3])
        // cool-down cut very short (2 min) after the last work lap still maps to the cool-down
        val m2 = WorkoutDetail.align(plan, listOf(601.0, 3300.0, 1707.0, 120.0).map { it to 0.0 })
        assertSame(plan[2], m2[2]); assertSame(plan[3], m2[3])
    }

    // ---- Work steps found by their exact length (warm-up split into laps, long recovery)
    @Test fun workStepsAnchorOnExactLength() {
        fun p(kind: WorkoutDetail.Kind, sec: Int) = WorkoutDetail.Plan(kind, sec, 0.0, 300.0, 320.0, 0, 1)
        val W = WorkoutDetail.Kind.WORK; val R = WorkoutDetail.Kind.RECOVERY
        val plan = listOf(p(WorkoutDetail.Kind.WARMUP, 900), p(W, 600), p(R, 60), p(W, 600), p(R, 60), p(W, 600), p(R, 60), p(W, 600), p(WorkoutDetail.Kind.COOLDOWN, 900))
        // 10'x4 SubT, 5 Dec: warm-up in two laps (8:29 + 6:31), reps 10:00 / 9:59 / 10:01 / 10:00, a 3:03 recovery, cool-down in two laps
        val laps = listOf(509.0, 391.0, 600.0, 62.0, 599.0, 183.0, 601.0, 60.0, 600.0, 500.0, 420.0).map { it to 0.0 }
        val m = WorkoutDetail.align(plan, laps)
        assertEquals(WorkoutDetail.Kind.WARMUP, m[0]!!.kind); assertEquals(WorkoutDetail.Kind.WARMUP, m[1]!!.kind)
        assertEquals(listOf(2, 4, 6, 8), m.indices.filter { m[it]?.kind == W })
        assertEquals(R, m[5]!!.kind)   // the long 3:03 recovery is still the recovery
        assertEquals(WorkoutDetail.Kind.COOLDOWN, m[9]!!.kind); assertEquals(WorkoutDetail.Kind.COOLDOWN, m[10]!!.kind)
        // a rep cut short: no anchoring, the general matching is used
        assertNull(WorkoutDetail.anchorWork(plan, listOf(900.0, 600.0, 60.0, 420.0, 60.0, 600.0, 60.0, 600.0, 900.0).map { it to 0.0 }))
    }

    // ---- Debug log
    @Test fun debugLogRedactsKeysAndHeaders() {
        val r = DebugLog.redact("GET /x Authorization: Basic QVBJX0tFWTpzZWNyZXQxMjM0NTY=\nOcp-Apim-Subscription-Key: abcdef0123456789 api-key=ABC-123-XYZ-999 https://h/p?apikey=zzz999&x=1")
        assertFalse(r, r.contains("QVBJX0tFWTpz")); assertFalse(r, r.contains("abcdef0123456789")); assertFalse(r, r.contains("ABC-123-XYZ-999")); assertFalse(r, r.contains("zzz999"))
        assertTrue(r, r.contains("x=1"))
        assertTrue(r.contains("[redacted]"))
        assertTrue(DebugLog.redact("Bearer abcdefghijkl").contains("[redacted]"))
        // the stored key is removed wherever it shows up, even without a label
        assertFalse(DebugLog.redact("sent 9f8e7d6c5b4a to server", listOf("9f8e7d6c5b4a")).contains("9f8e7d6c5b4a"))
    }

    @Test fun debugLogKeepsNewestLinesUnderTheCap() {
        val f = java.io.File.createTempFile("dbg", ".log"); f.deleteOnExit(); f.delete()
        for (i in 0 until 400) DebugLog.append(f, "line $i " + "x".repeat(80), true, max = 10_000)
        assertTrue(f.length() <= 10_000)
        val lines = f.readLines()
        assertTrue(lines.last().startsWith("line 399"))
        assertFalse(lines.any { it.startsWith("line 0 ") })
        assertTrue(lines.all { it.startsWith("line ") })   // no half line at the top
    }

    @Test fun debugLogOffWritesNothing() {
        val f = java.io.File.createTempFile("dbg", ".log"); f.deleteOnExit(); f.delete()
        DebugLog.append(f, "should not appear", false)
        assertFalse(f.exists())
        // off by default through the switch; once on it stays on until switched off
        assertFalse(DebugLog.isOn(ctx))
        DebugLog.setOn(ctx, true)
        assertTrue(DebugLog.isOn(ctx))
        assertTrue(DebugLog.isOn(ctx, System.currentTimeMillis() + 7L * 24 * 3_600_000))
        DebugLog.setOn(ctx, false)
        assertFalse(DebugLog.isOn(ctx))
        // a Wattson run turns it on and back off; one the user turned on stays on
        DebugLog.wattsonStart(ctx); assertTrue(DebugLog.isOn(ctx))
        DebugLog.wattsonEnd(ctx); assertFalse(DebugLog.isOn(ctx))
        DebugLog.setOn(ctx, true); DebugLog.wattsonStart(ctx); DebugLog.wattsonEnd(ctx)
        assertTrue(DebugLog.isOn(ctx))
        DebugLog.setOn(ctx, false)
        DebugLog.clear(ctx)
    }

    @Test fun debugLogFilterChips() {
        val lines = listOf("t|NET|GET /a -> 200", "t|DEC|why", "t|ERR|boom", "t|NET|GET /b -> 500")
        assertEquals(4, DebugLog.filtered(lines, DebugLog.Filter.ALL).size)
        assertEquals(2, DebugLog.filtered(lines, DebugLog.Filter.NETWORK).size)
        assertEquals(listOf("t|DEC|why"), DebugLog.filtered(lines, DebugLog.Filter.DECISIONS))
        assertEquals(listOf("t|ERR|boom"), DebugLog.filtered(lines, DebugLog.Filter.ERRORS))
    }

    // ---- Gym taps open the gym detail
    @Test fun gymSessionTapRoutesToGymDetail() {
        val hevyDay = LocalDate.of(2026, 11, 28)
        val days = setOf(hevyDay)
        // Unnamed "Intervals.icu Activity" on a Hevy day is the gym session
        assertTrue(GymRoute.isGymSession("Intervals.icu Activity", "", "2026-11-28", days))
        assertTrue(GymRoute.isGymSession("Intervals.icu Activity", "Workout", "2026-11-28T10:00:00", days))
        // Same name on a day without Hevy: not known to be gym
        assertFalse(GymRoute.isGymSession("Intervals.icu Activity", "", "2026-11-27", days))
        // Runs stay on the run page, even on a Hevy day
        assertFalse(GymRoute.isGymSession("Intervals.icu Activity", "Run", "2026-11-28", days))
        assertFalse(GymRoute.isGymSession("10'x3 SubT Repeats", "Run", "2026-11-28", days))
        // Weight-training type or a gym name
        assertTrue(GymRoute.isGymSession("Strength", "WeightTraining", "2026-11-20", emptySet()))
        assertTrue(GymRoute.isGymSession("Gym · Isometric", "", "2026-11-20", emptySet()))
    }

    // ---- Walk / hike suggestions
    @Test fun weekOutlookSuggestsWalkWhenRunningCannotFixIt() {
        val mon = java.time.LocalDate.of(2026, 11, 23)
        val rules = WeekOutlook.Rules(floor = 45.0, fatMin = 0.8, tolPct = 15)
        fun days(n: Int, ctl: Double, atl: Double) = (0 until n).map { Day(mon.plusDays(it.toLong()).toString(), ctl, atl) }
        // Saturday is the long run, Sunday too: nowhere to add easy running, and the week ends too fresh
        val left = listOf(WeekOutlook.Left(mon.plusDays(5), 30.0, true), WeekOutlook.Left(mon.plusDays(6), 30.0, true))
        val r = WeekOutlook.judge(days(5, 50.0, 45.0), 50.0, 45.0, left, 0, 0, rules, 0.75)!!
        assertEquals(WeekOutlook.State.AT_RISK, r.state)
        assertTrue(r.why!!, r.why!!.contains("too fresh"))
        val fix = r.fix!!
        assertTrue(fix.text, fix.text.startsWith("Walk") || fix.text.startsWith("Hike"))
        assertTrue(fix.adds.isNotEmpty())
        assertTrue(fix.adds.all { it.date == mon.plusDays(5) || it.date == mon.plusDays(6) })
        // never on race day
        val race = listOf(WeekOutlook.Left(mon.plusDays(5), 30.0, true), WeekOutlook.Left(mon.plusDays(6), 30.0, true, race = true))
        val r2 = WeekOutlook.judge(days(5, 50.0, 45.0), 50.0, 45.0, race, 0, 0, rules, 0.75)!!
        assertTrue(r2.fix?.adds.orEmpty().none { it.date == mon.plusDays(6) })
        // the plan the app writes: HR steps so the load counts
        assertEquals("- 60m 40-50% HR", SwapFlow.walkDoc(60, false, "n").lines().first())
        assertEquals("- 90m 50-60% HR", SwapFlow.walkDoc(90, true, "n").lines().first())
        assertEquals(0.3, WeekOutlook.WALK_PER_MIN, 0.0); assertEquals(0.5, WeekOutlook.HIKE_PER_MIN, 0.0)
    }

    // ---- Post-race recovery week
    @Test fun recoveryWindowLengthsAndOverlap() {
        assertEquals(7, Streaks.recoveryDays("RACE_A")); assertEquals(5, Streaks.recoveryDays("RACE_B")); assertEquals(3, Streaks.recoveryDays("RACE_C"))
        val sat = LocalDate.of(2026, 11, 28)
        val a = Streaks.RaceRef(sat, "RACE_A", "Marathon"); val c = Streaks.RaceRef(sat, "RACE_C", "10k")
        val nextMon = LocalDate.of(2026, 11, 30)
        assertEquals("Marathon", Streaks.recoveryRace(listOf(a), nextMon, nextMon.plusDays(6))!!.name)
        assertNotNull("C race: Sun, Mon, Tue are inside the 3-day window", Streaks.recoveryRace(listOf(c), nextMon, nextMon.plusDays(6)))
        assertNull("window over before the week after next", Streaks.recoveryRace(listOf(a), nextMon.plusDays(7), nextMon.plusDays(13)))
        assertNull("race on the Sunday leaves nothing in that week", Streaks.recoveryRace(listOf(Streaks.RaceRef(sat.plusDays(1), "RACE_A", "x")), nextMon.minusDays(7), sat.plusDays(1)))
        // outlook: not "won't pass" in a recovery week
        val lost = WeekOutlook.Result(WeekOutlook.State.LOST, "Form would end at 12: too fresh", null, 12.0)
        assertEquals(WeekOutlook.State.RECOVERY, WeekOutlook.applyRecovery(lost, "Marathon")!!.state)
        assertEquals(WeekOutlook.State.LOST, WeekOutlook.applyRecovery(lost, null)!!.state)
    }

    @Test fun freshWeekAfterRaceDoesNotBreakTheStreak() {
        val t = LocalDate.now()
        val badMonday = t.minusWeeks(3).with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
        val raceDay = badMonday.minusDays(2)   // Saturday
        fun series() = (150 downTo 0).map {
            val d = t.minusDays(it.toLong())
            val fresh = !d.isBefore(badMonday) && d.isBefore(badMonday.plusDays(7))
            // Fitness builds from the week after (the 2nd week after an A race must rise)
            Day(d.toString(), if (!d.isBefore(badMonday.plusDays(7))) 51.0 else 50.0, if (fresh) 30.0 else 52.0)
        }
        seedSeries(series(), listOf(Race(raceDay.toString(), "Marathon", "Run", "RACE_A")))
        val s = Streaks.compute(ctx)!!
        val wk = s.weeks.first { it.monday == badMonday }
        assertNull("recovery week doesn't count either way: ${wk.reasons}", wk.passed)
        assertTrue(wk.kind, wk.kind.startsWith("Recovery week after"))
        assertTrue(wk.kind.contains("Marathon"))
        assertTrue(s.weeks.none { it.complete && it.passed == false })
        assertEquals("streak continues through it", s.weeks.count { it.complete && it.passed == true }, s.weekStreak)
        // months don't count it as a failed week
        assertTrue(s.months.all { it.failedWeeks == 0 })
        // the same fresh week with no race fails, as before
        seedSeries(series())
        assertEquals(false, Streaks.compute(ctx)!!.weeks.first { it.monday == badMonday }.passed)
    }

    // ---- Completed vs plan
    private fun planRaw(name: String, planned: List<Triple<Int, Pair<Int, Int>, Boolean?>>, laps: List<Int>, groupReps: Int = 1, load: Int = 60, plannedLoad: Int = 100, date: String = "2026-11-29"): JSONObject {
        // planned: seconds, (lo%, hi%), warmup(true)/cooldown(false)/work(null)
        fun st(p: Triple<Int, Pair<Int, Int>, Boolean?>) = JSONObject().put("duration", p.first)
            .put("power", JSONObject().put("start", p.second.first).put("end", p.second.second).put("units", "%ftp")).also {
                if (p.third == true) it.put("warmup", true); if (p.third == false) it.put("cooldown", true) }
        val steps = org.json.JSONArray()
        if (groupReps > 1) {
            steps.put(st(planned.first()))
            val inner = org.json.JSONArray().put(st(planned[1])).put(JSONObject().put("duration", 180).put("power", JSONObject().put("start", 40).put("end", 55).put("units", "%ftp")))
            steps.put(JSONObject().put("reps", groupReps).put("steps", inner))
            steps.put(st(planned.last()))
        } else planned.forEach { steps.put(st(it)) }
        val ivs = org.json.JSONArray()
        laps.forEach { ivs.put(JSONObject().put("type", "WORK").put("moving_time", it).put("elapsed_time", it).put("distance", it * 3.0).put("average_watts", 250.0)) }
        return JSONObject()
            .put("a", JSONObject().put("id", "i1").put("name", name).put("type", "Run").put("start_date_local", date + "T08:00:00").put("moving_time", laps.sum()).put("icu_training_load", load).put("icu_ftp", 300.0).put("paired_event_id", 7))
            .put("i", JSONObject().put("icu_intervals", ivs))
            .put("e", JSONObject().put("id", 7).put("icu_training_load", plannedLoad).put("workout_doc", JSONObject().put("steps", steps)))
    }

    @Test fun completedVsPlanLongRunCutShort() {
        val plan = listOf(Triple(600, 55 to 65, true), Triple(3600, 64 to 67, null), Triple(3600, 67 to 70, null), Triple(600, 55 to 65, false))
        val det = WorkoutDetail.fromRaw(planRaw("120m E-Steady long run", plan, listOf(601, 2231, 1707, 363), load = 58, plannedLoad = 103), null)
        val v = det.vsPlan!!
        assertTrue(WorkoutDetail.showVsPlan(det))
        assertEquals(8400, v.plannedRunSec); assertEquals(4902, v.runSec)
        assertEquals(7200, v.plannedWorkSec); assertEquals(2231 + 1707, v.workSec)
        assertFalse(v.isReps)
        assertEquals(58, v.runPct)
        assertEquals("Ended 58 min early · load 58 of 103 planned", v.footnote())
        // each step carries its planned time; the third lap (cut short) has its band and is under 90 %
        assertEquals(listOf(600, 3600, 3600, 600), det.steps.map { it.plannedSec })
        assertTrue(WorkoutDetail.isDone(601, 600)); assertFalse(WorkoutDetail.isDone(2231, 3600))
        assertEquals(62, WorkoutDetail.donePct(2231, 3600)); assertEquals(47, WorkoutDetail.donePct(1707, 3600))
        assertTrue("band kept", det.steps[2].loW != null)
    }

    @Test fun completedVsPlanSubtReps() {
        val plan = listOf(Triple(900, 55 to 65, true), Triple(600, 88 to 92, null), Triple(900, 55 to 65, false))
        val det = WorkoutDetail.fromRaw(planRaw("10'x3 SubT Repeats", plan, listOf(928, 598, 235, 601, 235, 600, 1180), groupReps = 3, load = 68, plannedLoad = 62), null)
        val v = det.vsPlan!!
        assertTrue(WorkoutDetail.showVsPlan(det))
        assertTrue(v.isReps); assertEquals(3, v.repsPlanned); assertEquals(3, v.repsDone)
        assertEquals(1800, v.plannedWorkSec); assertEquals(598 + 601 + 600, v.workSec)
        assertEquals(600, v.repSec)
        assertEquals("All reps done · load 68 of 62 planned", v.footnote())
        // one rep missing
        val two = WorkoutDetail.fromRaw(planRaw("10'x3 SubT Repeats", plan, listOf(928, 598, 235, 601, 100), groupReps = 3), null).vsPlan!!
        assertEquals(2, two.repsDone)
        assertTrue(two.footnote(), two.footnote().startsWith("2 of 3 reps done") || two.footnote().startsWith("Ended"))
    }

    @Test fun completedVsPlanOnlyOnKeyWorkoutsWithAPlan() {
        val plan = listOf(Triple(600, 55 to 65, true), Triple(1800, 70 to 75, null), Triple(600, 55 to 65, false))
        // an ordinary easy run doesn't get the card
        assertFalse(WorkoutDetail.showVsPlan(WorkoutDetail.fromRaw(planRaw("Easy run", plan, listOf(600, 1800, 600), date = "2026-11-25"), null)))
        // a time trial does
        assertTrue(WorkoutDetail.showVsPlan(WorkoutDetail.fromRaw(planRaw("5K TT", plan, listOf(600, 1800, 600)), null)))
        // no planned event: no card
        val raw = planRaw("10'x3 SubT Repeats", plan, listOf(600, 1800, 600)); raw.remove("e")
        assertNull(WorkoutDetail.fromRaw(raw, null).vsPlan)
    }

    // ---- Strava gym activity -> manual intervals.icu activity
    private fun hevyDay(): HevyWorkout = HevyWorkout("h1", "Isos+", java.time.Instant.parse("2026-11-28T22:39:29Z"), java.time.Instant.parse("2026-11-28T23:20:29Z"), listOf(
        HevyExercise("Bench Press (Barbell)", "t4", listOf(HevySet("normal", 61.2, 3, 8.5, null), HevySet("normal", 61.2, 5, 9.0, null)))))

    @Test fun gymActivityIsNamedAfterWhatWasLifted() {
        val zone = java.time.ZoneId.of("America/New_York")
        val d = "2026-11-28"
        assertTrue(GymLink.isStravaId("21159756823")); assertFalse(GymLink.isStravaId("i215874417")); assertFalse(GymLink.isStravaId(null))
        val iso = HevyWorkout("h2", "Isos", hevyDay().start, hevyDay().end, listOf(HevyExercise("Leg Extension (Machine)", "t9", listOf(HevySet("normal", 79.4, 8, null, null)))))
        // an activity the app named Isometric on a bench day is renamed; its load is never changed
        val misnamed = Workout("Gym · Isometric", "WeightTraining", 2100, 5, 0.0, WorkoutStatus.DONE, date = d, activityId = "i999")
        val r = GymLink.renames(listOf(misnamed), listOf(hevyDay()), zone = zone).single()
        assertEquals("Gym · Compound · Bench", r.name); assertNull(r.load)
        assertNull(GymLink.renames(listOf(misnamed), listOf(hevyDay()), setOf("i999"), zone).single().load)
        assertTrue(GymLink.renames(listOf(misnamed), listOf(iso), zone = zone).isEmpty())
    }

    @Test fun existingCopiesAreNeverLoaded() {
        val zone = java.time.ZoneId.of("America/New_York")
        val d = "2026-11-28"
        val plan = Workout("GYM #1", "WeightTraining", 1200, 5, 0.0, WorkoutStatus.PLANNED, date = d, eventId = 136501241L)
        val stub = Workout("Intervals.icu Activity", "", 0, 0, 0.0, WorkoutStatus.DONE, date = d, activityId = "21159756824", startLocal = "2026-11-28T17:39:29")
        val realStrava = Workout("Compounds. Squat", "WeightTraining", 1800, 8, 0.0, WorkoutStatus.DONE, date = d, activityId = "21159756823", startLocal = "2026-11-28T17:39:29")
        // the copy: same start second as the Strava session; a watch's own gym activity (other start) is not a copy
        val copy = Workout("Gym · Isometric", "WeightTraining", 1200, 5, 0.0, WorkoutStatus.DONE, date = d, activityId = "i777", startLocal = "2026-11-28T17:39:29", eventId = 136501241L)
        val garmin = Workout("Strength", "WeightTraining", 2400, 20, 0.0, WorkoutStatus.DONE, date = d, activityId = "i888", startLocal = "2026-11-28T17:35:02")
        assertEquals(setOf("i777"), GymLink.copies(listOf(stub, copy, garmin)))
        assertTrue(GymLink.copies(listOf(copy, garmin)).isEmpty())
        // a copy linked to its plan shows the plan's start: known by being typed in
        assertEquals(setOf("i777"), GymLink.copies(listOf(stub, copy.copy(startLocal = "2026-11-28T00:00:00", manual = true), garmin)))
        val zero = copy.copy(load = 0, eventId = null)
        assertTrue(GymLink.plan(listOf(zero), listOf(plan), listOf(hevyDay()), emptySet(), zone, copies = setOf("i777")).isEmpty())
        assertTrue(GymLink.plan(listOf(zero), listOf(plan), listOf(hevyDay()), emptySet(), zone).any { it.load != null })
        // the stub shows with Hevy's name and duration, and the real Strava session is never hidden
        val shown = GymLink.fillStravaFromHevy(listOf(stub), listOf(hevyDay()), zone).single()
        assertEquals("Gym · Compound · Bench", shown.name); assertEquals(41 * 60, shown.seconds)
        assertTrue(realStrava in GymLink.hideStravaStubs(listOf(realStrava, copy)))
    }

    @Test fun watchRecordingWinsOverHevyAndTheOneWithLoadWinsOverNone() {
        val d = "2026-11-10"
        val strava = Workout("Gym", "WeightTraining", 2000, 6, 0.0, WorkoutStatus.DONE, date = d, activityId = "20000000001", startLocal = "2026-11-10T18:00:20")
        val garmin = Workout("Strength", "WeightTraining", 2040, 9, 0.0, WorkoutStatus.DONE, date = d, activityId = "i50", startLocal = "2026-11-10T18:00:02")
        val one = GymLink.mergeTwins(listOf(garmin, strava)).single()
        assertEquals("i50", one.activityId); assertEquals("the watch's load stays", 9, one.load)
        assertEquals("the watch has none: Hevy's", 6, GymLink.mergeTwins(listOf(garmin.copy(load = 0), strava)).single().load)
        // the app's own copy takes Hevy's load, whatever it carries
        assertEquals(6, GymLink.mergeTwins(listOf(garmin.copy(manual = true), strava)).single().load)
        // another gym session hours later is its own
        assertEquals(2, GymLink.mergeTwins(listOf(garmin.copy(startLocal = "2026-11-10T07:00:00"), strava)).size)
    }

    @Test fun gymWithoutLoadIsSaidOnceWithThePlansLoad() {
        val today = LocalDate.of(2026, 11, 12)
        val stub = Workout("Gym · Compound · Bench", "WeightTraining", 2000, 0, 0.0, WorkoutStatus.DONE, date = "2026-11-11", activityId = "20000000001")
        val plan = Workout("Gym", "WeightTraining", 1200, 5, 0.0, WorkoutStatus.PLANNED, date = "2026-11-11", eventId = 7L)
        assertEquals(listOf(stub to 5), GymLink.noLoad(listOf(stub), listOf(plan), today))
        assertTrue("has a load", GymLink.noLoad(listOf(stub.copy(load = 6)), listOf(plan), today).isEmpty())
        assertTrue("no plan, nothing to type", GymLink.noLoad(listOf(stub), emptyList(), today).isEmpty())
        assertTrue("today can still get its load", GymLink.noLoad(listOf(stub), listOf(plan), LocalDate.of(2026, 11, 11)).isEmpty())
        assertTrue("too old", GymLink.noLoad(listOf(stub), listOf(plan), LocalDate.of(2026, 11, 20)).isEmpty())
        val watch = Workout("Strength", "WeightTraining", 2000, 8, 0.0, WorkoutStatus.DONE, date = "2026-11-11", activityId = "i5")
        assertTrue("the watch recording carries it", GymLink.noLoad(listOf(stub, watch), listOf(plan), today).isEmpty())
    }

    @Test fun copyAndStravaTwinAreOneSession() {
        val d = "2026-12-10"
        // planned event 136501142 merged with the app's copy i221113863 (load 0, plan load 5), and the Strava stub with the heart-rate load
        val copy = Workout("Gym · Isometric", "WeightTraining", 1425, 0, 0.0, WorkoutStatus.DONE, date = d, plannedLoad = 5,
            activityId = "i221113863", eventId = 136501142L, startLocal = "2026-12-10T18:10:34", plannedSeconds = 1200)
        val stub = Workout("Intervals.icu Activity", "", 1425, 10, 0.0, WorkoutStatus.DONE, date = d, activityId = "21302930593", startLocal = "2026-12-10T18:10:34")
        val run = Workout("Easy run", "Run", 3000, 40, 8000.0, WorkoutStatus.DONE, date = d, activityId = "i1")
        val hevy = HevyWorkout("h1", "Deadlift day", java.time.Instant.parse("2026-12-10T18:10:34Z"), java.time.Instant.parse("2026-12-10T18:34:19Z"),
            listOf(HevyExercise("Deadlift (Barbell)", "t1", listOf(HevySet("normal", 100.0, 5, null, null)))))
        val zone = java.time.ZoneOffset.UTC
        // the order Prefs.snapshot applies them: hide stubs, fill from Hevy, merge twins
        val filled = GymLink.fillStravaFromHevy(GymLink.hideStravaStubs(listOf(copy, stub, run)), listOf(hevy), zone)
        assertEquals(3, filled.size)
        val one = GymLink.mergeTwins(filled).filter { GymPlan.isGym(it) }.single()
        assertEquals("Gym · Compound · Deadlift", one.name)
        assertEquals(1425, one.seconds); assertEquals(10, one.load); assertEquals(5, one.plannedLoad)
        assertEquals(WorkoutStatus.DONE, one.status)
        assertEquals("i221113863", one.activityId); assertEquals(136501142L, one.eventId)
        // the day's done load is the Strava one's, once: totals do not change (copy 0 + stub 10 before, 10 after)
        assertEquals(LoadFactors.sum(filled.filter { it.status == WorkoutStatus.DONE }), LoadFactors.sum(GymLink.mergeTwins(filled).filter { it.status == WorkoutStatus.DONE }))
        assertEquals(2, GymLink.mergeTwins(filled).size)
        // a copy that already carries the activity's own name keeps it; runs and other days are untouched
        val named = copy.copy(name = "Gym · Compound · Deadlift")
        assertEquals("Gym · Compound · Deadlift", GymLink.mergeTwins(listOf(named, stub.copy(name = "Gym · Compound · Deadlift", type = "WeightTraining", seconds = 1425))).single().name)
        assertEquals(listOf(copy, run), GymLink.mergeTwins(listOf(copy, run)))
        assertEquals("Easy run", GymLink.mergeTwins(filled).first { it.type == "Run" }.name)
        val other = stub.copy(date = "2026-12-09", name = "Gym · Compound · Squat", type = "WeightTraining", seconds = 1800)
        assertEquals(3, GymLink.mergeTwins(listOf(copy, other, run)).size)
        // a Strava session with no load is not a twin (hideStravaStubs handles it)
        assertEquals(2, GymLink.mergeTwins(listOf(copy, stub.copy(load = 0))).size)
    }

    @Test fun stravaStubIsHiddenOnceTheManualActivityExists() {
        val d = "2026-11-28"
        val strava = Workout("Intervals.icu Activity", "", 0, 0, 0.0, WorkoutStatus.DONE, date = d, activityId = "21159756823")
        val manual = Workout("Gym · Isometric", "WeightTraining", 2460, 5, 0.0, WorkoutStatus.DONE, date = d, activityId = "i777")
        val run = Workout("Easy run", "Run", 3000, 40, 8000.0, WorkoutStatus.DONE, date = d, activityId = "i1")
        assertEquals(listOf(strava, run), GymLink.hideStravaStubs(listOf(strava, run)))
        assertEquals(listOf(manual, run), GymLink.hideStravaStubs(listOf(strava, manual, run)))
        // other days are untouched
        val other = strava.copy(date = "2026-11-27", activityId = "123456789012")
        assertTrue(other in GymLink.hideStravaStubs(listOf(other, manual)))
        // the history shows the manual activity and its undo
        val rec = FixLog.Rec("r1", 0L, d, FixLog.Why.MANUAL_GYM, FixLog.Kind.ACTIVITY_CREATED, "i777", "Gym · Isometric", null,
            JSONObject().put("name", "Gym · Isometric").put("moving_time", 2460).put("icu_training_load", 5))
        assertTrue(rec.undoable)
        assertTrue(FixLog.describe(rec), FixLog.describe(rec).contains("added gym activity Gym · Isometric (41 min), load 5"))
    }
    // ================================================================ 30 Nov: started windows are clipped to now

    private fun win(a: Long, b: Long) = Weather.Window(a, b, 0.0, false, false, false, false, false, 5, 5, emptyList(), null, null, null, null, null, 0.0, 0.0, 0.0, null, null)

    @Test fun startedWindowStaysWhileACutRunFits() {
        val d = RW_WINTER
        val w = win(rwT(d, 15, 15), rwT(d, 17, 10))
        val need = (72 + 20) * 60L       // 1h12 run + 20 min buffer
        assertEquals("cut up to 18 min (a quarter of 72): 74 min must still fit", 74 * 60L, Weather.fitSec(need, 72))
        val at345 = Weather.ahead(listOf(w), rwT(d, 15, 45), need, Weather.fitSec(need, 72)).single()
        assertTrue(at345.narrow)
        assertEquals("85 min left, 92 needed", 7, RwText.overMin(72, need, rwT(d, 15, 45), at345))
        assertEquals("Short on time: start now and cut about 7 min (drop a rep or two, trim warm-up and cool-down) to fit by 17:10",
            RwText.cutLine(Weather.RunType.SUBT, 72, need, rwT(d, 15, 45), at345, UTC))
        assertNull("run + buffer fits: no line", RwText.cutLine(Weather.RunType.SUBT, 72, need, rwT(d, 15, 30), Weather.ahead(listOf(w), rwT(d, 15, 30), need).single(), UTC))
        assertTrue("at 16:00 even an 18 min cut doesn't fit: missed", Weather.ahead(listOf(w), rwT(d, 16), need, Weather.fitSec(need, 72)).isEmpty())
    }

    @Test fun cutToFitDropsRepsAndTrimsWarmCool() {
        val desc = "Warmup\n- 15m 60-70%\n\nMain set 6x\n- 6m 95-100%\n- 1m 50%\n\nCooldown\n- 10m 60%"
        // 15 + 6×7 + 10 = 67 min
        val c5 = SessionRules.cutToFit(desc, 5 * 60)!!
        assertEquals("cool-down −5m", c5.note)
        val c7 = SessionRules.cutToFit(desc, 7 * 60)!!
        assertEquals("one rep is exactly 7 min", "6× → 5×", c7.note)
        val c17 = SessionRules.cutToFit(desc, 17 * 60)!!
        assertEquals(67 * 60 - c17.newSeconds, c17.oldSeconds - c17.newSeconds)
        assertTrue(c17.note, c17.oldSeconds - c17.newSeconds in 17 * 60..19 * 60)
        assertTrue("targets untouched", c17.text.contains("- 6m 95-100%") && c17.text.contains("60-70%"))
        assertNull("over 3 reps + 10 min of trims can't be cut", SessionRules.cutToFit(desc, 40 * 60))
    }

    @Test fun startedWindowIsClippedAndDroppedWhenTooShort() {
        val d = RW_WINTER
        val need = 90 * 60L
        val w = win(rwT(d, 11, 45), rwT(d, 14))
        assertTrue("11:45-14:00 at 12:54 with a 60 min run (66 min left < 90): dropped", Weather.ahead(listOf(w), rwT(d, 12, 54), need).isEmpty())
        val kept = Weather.ahead(listOf(w), rwT(d, 12, 20), need).single()
        assertEquals("clipped to the next quarter hour", rwT(d, 12, 30), kept.start)
        assertEquals(rwT(d, 14), kept.end)
        assertTrue("exactly 90 min left is tight", kept.narrow)
        assertEquals("not started: untouched", listOf(w), Weather.ahead(listOf(w), rwT(d, 9), need))
        assertTrue("closed: gone", Weather.ahead(listOf(w), rwT(d, 14, 1), need).isEmpty())
        assertEquals("another day: all", listOf(w), Weather.ahead(listOf(w), null, need))
        assertEquals(rwT(d, 13), Weather.ceil15(rwT(d, 12, 54)))
        assertEquals(rwT(d, 12, 45), Weather.ceil15(rwT(d, 12, 45)))
    }

    @Test fun planDropsAStartedWindowThatCannotFitAnyMore() {
        val d = RW_WINTER
        val hours = rwDay { h -> if (h < 14) rwHour(d, h, temp = 8.0, cloud = 90.0, uv = 0.3) else rwHour(d, h, temp = 8.0, rain = 2.0, pct = 90.0) }
        val run = rwRun(Weather.RunType.EASY, 60)
        fun at(h: Int, m: Int) = Weather.plan(d, hours, emptyList(), listOf(rwWinSun(d)), run, rwS, rwT(d, h, m), UTC)
        val late = at(12, 54)
        assertTrue("window kept in the day's list", late.windows.isNotEmpty())
        assertTrue("but nothing left to run in", late.passed)
        assertTrue(RwText.headline(late, UTC, rwT(d, 12, 54)).none)
        val early = at(12, 20)
        assertFalse(early.passed)
        assertEquals(rwT(d, 12, 30), early.window!!.start)
        assertEquals("Tight: 12:30–14:00 ⚠", RwText.headline(early, UTC, rwT(d, 12, 20)).text)
    }
    @Test fun missedPartOfAWindowIsKeptAlongsideTheClippedOne() {
        val d = RW_WINTER
        val need = 90 * 60L
        val w = win(rwT(d, 11, 45), rwT(d, 14))
        val kept = Weather.views(listOf(w), rwT(d, 12, 20), need).single()
        assertEquals("the original span stays", w, kept.full)
        assertEquals("usable from the next quarter hour", rwT(d, 12, 30), kept.usable!!.start)
        assertEquals("passed part is dotted: original start to the clip", rwT(d, 11, 45) to rwT(d, 12, 30), kept.passed)
        assertFalse(kept.missed)
        val missed = Weather.views(listOf(w), rwT(d, 12, 54), need).single()
        assertEquals("still there, never removed", w, missed.full)
        assertNull(missed.usable)
        assertTrue(missed.missed)
        assertEquals("the whole window is dotted", rwT(d, 11, 45) to rwT(d, 14), missed.passed)
        val ahead = Weather.views(listOf(w), rwT(d, 9), need).single()
        assertNull(ahead.passed); assertSame(w, ahead.usable)
        val chart = RwChart.spec(rwWinPlan(d, rwDay { h -> rwHour(d, h, cloud = 90.0, uv = 0.3, rain = if (h >= 14) 2.0 else 0.0) }, rwRun(Weather.RunType.EASY, 60), rwWinSun(d)), rwS, UTC, rwT(d, 12, 54))
        val seg = chart.wins.first()
        assertTrue("original start kept in the chart", seg.a < seg.usableFrom || seg.missed)
    }
    @Test fun headsUpHasAStartByTime() {
        val d = RW_DATE
        val w = rwT(d, 7) to rwT(d, 14)
        val n = RwText.headsUpNote(w, rwT(d, 12, 53), "Easy 60", UTC, 60, 5)
        assertEquals("67 min left (ends 14:00) · start by 12:55 for your 60 min", n.title)
        assertEquals(rwT(d, 12, 55), RwText.startBy(w.second, 60, 5))
        val tight = RwText.headsUpNote(w, rwT(d, 13, 10), "Easy 60", UTC, 60, 5, listOf(w, rwT(d, 15) to rwT(d, 20)))
        assertEquals("Too tight now · next 15:00–20:00", tight.title)
        assertEquals("tomorrow 07:00–15:00", RwText.nextAfter(w, listOf(w), listOf(rwT(d.plusDays(1), 7) to rwT(d.plusDays(1), 15)), UTC))
        assertEquals("no more windows today", RwText.nextAfter(w, listOf(w), emptyList(), UTC))
        assertEquals("ready time defaults to 5", 5, NotifySettings.readyMin(ctx))
    }

    @Test fun headsUpRefiresWhenAShiftMakesTheRunPossible() {
        val d = LocalDate.now()
        val w1 = rwT(d, 7) to rwT(d, 14)
        val note = RwText.Note("Too tight now · next 15:00–20:00", "")
        Notifier.windowLeft(ctx, note, d, w1, fits = false)
        assertEquals("1", Prefs.lastNotified(ctx, "rw_left_tight"))
        assertFalse("same window, still tight: once", RwText.headsUpSend(true, true, false))
        assertTrue("longer window now fits: send again", RwText.headsUpSend(true, true, true))
        assertFalse("already sent a fitting one", RwText.headsUpSend(true, false, true))
        assertTrue("a new window", RwText.headsUpSend(false, false, true))
        Notifier.windowLeft(ctx, RwText.Note("fits", ""), d, w1.first to w1.second + 3600, fits = true)
        assertEquals("0", Prefs.lastNotified(ctx, "rw_left_tight"))
    }
    // ================================================================ 30 Nov: gym hours, notification plan

    // made-up gyms, hours and dates (the real ones live only on the phone)
    private val ghText = """
        2027-03-01 08:00-16:00
        2027-03-02..2027-03-03 closed
        2027-03-08..2027-03-19 break
        2027-03-22..2027-03-24 holiday
        2027-03-25..2027-03-28 closed
        2027-03-31 closed
        2027-04-01..2027-04-11 break
        Gym B 2027-02-20..2027-03-14 closed
        Gym B 2027-03-15 closed
    """.trimIndent()
    private val gh = GymHours.Config(exceptions = GymHours.parseExceptions(ghText))
    private fun gd(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d)

    @Test fun gymHoursDatedExceptionsParse() {
        val A = GymHours.GYM_1
        assertTrue("2027-03-26 closed", GymHours.hoursFor(gh, A, gd(2027, 3, 26)).isClosed)
        val brk = GymHours.hoursFor(gh, A, gd(2027, 3, 10))
        assertEquals("2027-03-10 break hours (Wed)", GymHours.Kind.BREAK, brk.kind); assertEquals("07:00–20:00", brk.text())
        val mon = GymHours.hoursFor(gh, A, gd(2027, 2, 22))
        assertEquals("2027-02-22 is a regular Monday", GymHours.Kind.REGULAR, mon.kind); assertEquals("06:30–22:30", mon.text())
        assertEquals("Fri", "06:30–21:00", GymHours.hoursFor(gh, A, gd(2027, 2, 26)).text())
        assertEquals("Sat", "09:00–19:00", GymHours.hoursFor(gh, A, gd(2027, 2, 27)).text())
        assertEquals("1 Mar 08-16", "08:00–16:00", GymHours.hoursFor(gh, A, gd(2027, 3, 1)).text())
        assertTrue(GymHours.hoursFor(gh, A, gd(2027, 3, 3)).isClosed)
        assertEquals(GymHours.Kind.HOLIDAY, GymHours.hoursFor(gh, A, gd(2027, 3, 23)).kind)
        assertEquals("break weekend", "09:00–17:00", GymHours.hoursFor(gh, A, gd(2027, 4, 10)).text())
        assertTrue(GymHours.hoursFor(gh, A, gd(2027, 3, 31)).isClosed)
        assertFalse("regular again after the break", GymHours.isSpecial(gh, A, gd(2027, 4, 12)))
        assertTrue(GymHours.isSpecial(gh, A, gd(2027, 3, 23)))
        val parsed = GymHours.parseExceptions("# c\n2026-12-25 closed\nGym B 2026-12-01..2026-12-05 08:00-12:00\nnonsense\n2026-13-45 closed")
        assertEquals(2, parsed.size)
        assertEquals(GymHours.Kind.CUSTOM, parsed[1].kind); assertEquals(GymHours.GYM_2, parsed[1].gym); assertEquals(8 * 60, parsed[1].open)
        assertEquals(listOf("nonsense", "2026-13-45 closed"), GymHours.badLines("# c\n2026-12-25 closed\nnonsense\n2026-13-45 closed"))
    }

    @Test fun oneGymsClosureMovesYouToTheOther() {
        val A = GymHours.GYM_1; val B = GymHours.GYM_2
        assertTrue(GymHours.hoursFor(gh, B, gd(2027, 2, 22)).isClosed)
        assertEquals(A, GymHours.effectiveGym(gh, B, gd(2027, 2, 22)))
        assertEquals(A, GymHours.effectiveGym(gh, B, gd(2027, 3, 14)))
        assertEquals("Gym B is back after its reopening-day closure", B, GymHours.effectiveGym(gh, B, gd(2027, 3, 16)))
        assertEquals(A, GymHours.effectiveGym(gh, A, gd(2027, 2, 22)))
        assertEquals("a closure of both gyms stays with the chosen one", B, GymHours.effectiveGym(gh, B, gd(2027, 3, 26)))
    }

    @Test fun gymLeaveByMaths() {
        val close = 21 * 60
        assertEquals("21:00 − 20 − 15", 20 * 60 + 25, GymHours.leaveBy(close, 20))
        assertEquals("heads-up at session + travel + 15 before closing", 20 * 60 + 10, GymHours.headsUpAt(close, 20))
        assertEquals("Gym A closes 21:00 · leave by 20:25 (20 min there + 15 min session)", GymHours.closingText("Gym A", close, 20))
        assertEquals(GymHours.Closing.NONE, GymHours.closingState(20 * 60 + 9, 6 * 60, close, 20))
        assertEquals(GymHours.Closing.HEADS_UP, GymHours.closingState(20 * 60 + 10, 6 * 60, close, 20))
        assertEquals(GymHours.Closing.LAST_CALL, GymHours.closingState(20 * 60 + 25, 6 * 60, close, 20))
        assertEquals(GymHours.Closing.TOO_LATE, GymHours.closingState(20 * 60 + 36, 6 * 60, close, 20))
        assertEquals("a longer trip moves it earlier", 19 * 60 + 55, GymHours.leaveBy(close, 50))
    }

    @Test fun runFirstGatesTheGymNudges() {
        assertFalse("run pending", GymHours.nudgesOpen(runPlanned = true, runDone = false, runImpossible = false))
        assertTrue("run logged", GymHours.nudgesOpen(true, true, false))
        assertTrue("no window left or swapped away", GymHours.nudgesOpen(true, false, true))
        assertTrue("no run planned", GymHours.nudgesOpen(false, false, false))
    }

    @Test fun specialDayEarlyNotice() {
        val h = GymHours.hoursFor(gh, GymHours.GYM_1, gd(2027, 3, 23))
        assertEquals("Gym A open 10:00–15:00 today (holiday hours) · run 11:00–12:00 window, then gym by 14:25",
            GymHours.specialNotice("Gym A", h, 20, "11:00–12:00"))
        assertEquals("Gym A open 10:00–15:00 today (holiday hours) · gym by 14:25", GymHours.specialNotice("Gym A", h, 20, null))
        assertEquals("Gym A closed today. Iso session at home, or move gym to tomorrow?",
            GymHours.specialNotice("Gym A", GymHours.hoursFor(gh, GymHours.GYM_1, gd(2027, 3, 26)), 20, "08:00–09:00"))
    }

    @Test fun missedRunFallbackTexts() {
        val zone = UTC
        val d = RW_WINTER
        val night = win(rwT(d, 20), rwT(d, 21, 30)).copy(minTemp = 8.0, maxTemp = 10.0, night = true)
        assertEquals("Night run 20:00–21:30 · 48°F (9°C), dry", RwText.nightLine(night, zone))
        assertEquals("rain says so", "Night run 20:00–21:30 · 48°F (9°C), rain", RwText.nightLine(night.copy(wet = true), zone))
        assertNull(RwText.nightLine(null, zone))
        val close = 22 * 60 + 30
        val by = GymHours.leaveBy(close, 20, 60)
        assertEquals("Treadmill at Gym A · open till 22:30 · leave home by 21:10", RwText.treadmillLine("Gym A", close, by, 21 * 60, false))
        assertEquals("then gym after on a gym day", "Treadmill at Gym A · open till 22:30 · leave home by 21:10 · then gym after", RwText.treadmillLine("Gym A", close, by, 21 * 60, true))
        assertNull("gym closed", RwText.treadmillLine(null, close, by, 21 * 60, true))
        assertNull("too late to leave", RwText.treadmillLine("Gym A", close, by, 22 * 60 + 30, false))
        assertEquals(2, RwText.fallbackLines(night, zone, "Gym A", close, by, 21 * 60, false).size)
        assertEquals("no night window: only the treadmill", 1, RwText.fallbackLines(null, zone, "Gym A", close, by, 21 * 60, false).size)
        assertEquals("no night window and the gym closed: nothing", 0, RwText.fallbackLines(null, zone, null, close, by, 21 * 60, false).size)
        assertEquals("night window, gym closed", listOf("Night run 20:00–21:30 · 48°F (9°C), dry"), RwText.fallbackLines(night, zone, null, close, by, 21 * 60, true))
        assertTrue("on by default", NotifySettings.isOn(ctx, NotifySettings.cat("rw_fallback")))
        assertEquals(NotifySettings.G_RW, NotifySettings.cat("rw_fallback").group)
    }

    @Test fun notificationSettingsDefaults() {
        val N = NotifySettings
        assertEquals(listOf("rw", "load", "gym", "mot", "other"), N.GROUPS.map { it.first })
        for ((g, _) in N.GROUPS) { assertTrue("$g master on by default", N.groupOn(ctx, g)); assertTrue("section $g has items", N.catsIn(g).isNotEmpty()) }
        for (c in N.CATS) { assertTrue("${c.key} is in a section", N.GROUPS.any { it.first == c.group }); assertTrue("${c.key} has an example", c.example.isNotBlank()); assertTrue("${c.key} has a description", c.help.isNotBlank()) }
        assertEquals("keys are unique", N.CATS.size, N.CATS.map { it.key }.toSet().size)
        for (k in listOf("workout", "reminder", "recovery", "rhr", "deviations", "eftp", "taper", "streak", "update", "rw_tomorrow", "rw_today", "rw_shift", "rw_missed", "rw_left", "swap_missed", "swap_risk")) N.cat(k)
        assertFalse("the reminder stays off by default", N.isOn(ctx, N.cat("reminder")))
        assertEquals(20, GymHours.Store.travel(ctx, GymHours.GYM_1)); assertEquals(20, GymHours.Store.travel(ctx, GymHours.GYM_2))
        assertEquals(5, N.readyMin(ctx))
        assertEquals(7 * 60 + 30, N.time(ctx, N.cat("gym_special")))
        assertTrue("the special-day notice wakes the app at 07:30", N.wakeTimes(ctx).any { it.hour == 7 && it.minute == 30 })
        for (k in listOf("gym_after", "gym_closing", "gym_last", "gym_special", "mot_streak", "mot_why", "load_wed", "load_gap", "load_trend")) assertTrue("$k on by default", N.isOn(ctx, N.cat(k)))
        N.setGroupOn(ctx, N.G_GYM, false)
        assertFalse("master off silences the section", N.isOn(ctx, N.cat("gym_after")))
        assertTrue("the item's own switch is kept", N.ownOn(ctx, N.cat("gym_after")))
        assertTrue(N.isOn(ctx, N.cat("mot_why")))
        N.setGroupOn(ctx, N.G_GYM, true)
        N.setOn(ctx, N.cat("rw_left"), false)
        assertFalse("a choice made earlier carries over under the same key", N.isOn(ctx, N.cat("rw_left")))
        GymHours.Store.setTravel(ctx, GymHours.GYM_2, 35)
        assertEquals(35, GymHours.Store.config(ctx).travelMin(GymHours.GYM_2))
        GymHours.Store.setDay(ctx, GymHours.GYM_1, 0, GymHours.Day(GymHours.Kind.REGULAR, 7 * 60, 22 * 60))
        assertEquals("07:00–22:00", GymHours.hoursFor(GymHours.Store.config(ctx), GymHours.GYM_1, gd(2026, 11, 30)).text())
        GymHours.Store.setExceptionsText(ctx, "2026-11-30 closed")
        assertTrue(GymHours.hoursFor(GymHours.Store.config(ctx), GymHours.GYM_1, gd(2026, 11, 30)).isClosed)
    }

    @Test fun motivationLinesRotateWithoutRepeatingWithinTwoWeeks() {
        val d0 = gd(2026, 12, 1)
        var used = emptyMap<String, LocalDate>()
        val seen = ArrayList<String>()
        for (i in 0 until Motivation.GYM_WHY.size) {
            val l = Motivation.pick(Motivation.GYM_WHY, used, d0.plusDays(i.toLong()))!!
            seen += l.id
            used = used + (l.id to d0.plusDays(i.toLong()))
        }
        assertEquals("nine different lines on nine days", Motivation.GYM_WHY.size, seen.toSet().size)
        assertNull("all used within 14 days", Motivation.pick(Motivation.GYM_WHY, used, d0.plusDays(10)))
        assertNotNull("after two weeks the first is back", Motivation.pick(Motivation.GYM_WHY, used, d0.plusDays(14 + 8)))
        assertEquals(used, Motivation.parseUsed(Motivation.encodeUsed(used, d0.plusDays(9))))
        assertEquals("Gym streak at stake: 2 of 3 this week · 9 weeks running. One more by Sunday keeps it.", Motivation.streakAtStake(2, 3, 9, 2))
        assertNull("no streak, nothing at stake", Motivation.streakAtStake(2, 3, 0, 3))
        assertNull("plenty of days left", Motivation.streakAtStake(0, 3, 9, 7))
        assertEquals("Squat: hit 5s at 145 → 150 next week. Intermediate at this pace by Mar 2027.",
            Motivation.liftStep(Gym.Lift.SQUAT, 5, 145.0, 5.0, "Intermediate", 4, gd(2026, 11, 30)))
        assertEquals(Motivation.Win.BACK_TO_BEST, Motivation.win(listOf(200.0, 210.0, 150.0, 205.0)))
        assertEquals(Motivation.Win.NEW_BEST, Motivation.win(listOf(200.0, 210.0, 215.0)))
        assertEquals(Motivation.Win.NONE, Motivation.win(listOf(200.0, 210.0, 190.0)))
        assertEquals(17 * 60 + 30, Motivation.usualGymMinute(listOf(17 * 60, 17 * 60 + 30, 18 * 60, 17 * 60 + 40, 6 * 60)))
        assertNull("too few sessions", Motivation.usualGymMinute(listOf(17 * 60, 17 * 60 + 30)))
        assertTrue(Motivation.nearUsual(17 * 60 + 20, 17 * 60 + 30)); assertFalse(Motivation.nearUsual(15 * 60, 17 * 60 + 30))
        assertEquals("November: 17 runs, 9 gym sessions, load 2,410. Streak held all month.", Motivation.recap("November", 17, 9, 2410, true))
    }

    @Test fun runningLoadRules() {
        assertEquals("Load pace: 118 of 130 planned so far (91%)", LoadRules.pace(118, 130)!!.title)
        assertTrue(LoadRules.pace(118, 130)!!.body.startsWith("A little behind"))
        assertNull("too little planned to judge", LoadRules.pace(5, 10))
        assertEquals(45, LoadRules.gap(300, 120, 135))
        assertEquals(0, LoadRules.gap(300, 200, 150))
        assertTrue(LoadRules.gapMatters(45, 300)); assertFalse(LoadRules.gapMatters(15, 300))
        assertEquals("45 load at 0.75 a minute is 60 min", 60, LoadRules.easyMinutes(45, 0.75))
        assertEquals(20, LoadRules.easyMinutes(5, 0.75))
        assertTrue(LoadRules.trend(3.1).contains("right in the +2…+4 range"))
        assertTrue(LoadRules.trend(0.4).contains("below"))
        assertTrue(LoadRules.trend(-1.0).contains("slipping"))
        assertTrue(LoadRules.trend(6.0).contains("faster than +4"))
    }

    @Test fun trendNamesARaceTaperAndRecoveryInsteadOfSlipping() {
        val race = Streaks.RaceRef(LocalDate.of(2026, 11, 22), "RACE_A", "Town A Half")
        val since = LocalDate.of(2026, 11, 9)
        val w = LoadRules.raceWindow(listOf(race), since, LocalDate.of(2026, 12, 7))!!
        assertTrue(w.taper && w.recovery)
        assertEquals("Fitness −3.8 since 9 Nov, through the Town A Half taper and recovery: expected", LoadRules.trend(-3.8, since, w))
        // only the recovery in the window
        val rec = LoadRules.raceWindow(listOf(race), LocalDate.of(2026, 11, 25), LocalDate.of(2026, 12, 23))!!
        assertTrue(!rec.taper && rec.recovery)
        assertTrue(LoadRules.trend(-2.0, LocalDate.of(2026, 11, 25), rec).contains("through the Town A Half recovery: expected"))
        // a race well outside the window changes nothing
        assertNull(LoadRules.raceWindow(listOf(race), LocalDate.of(2027, 1, 10), LocalDate.of(2027, 2, 7)))
        assertTrue(LoadRules.trend(-1.0, since, null).contains("slipping"))
    }
    @Test fun hourListWindowLabels() {
        val d = RW_WINTER
        val need = 90 * 60L
        val w = win(rwT(d, 11, 45), rwT(d, 14))
        fun label(now: Long?) = RwHourList.windowLabel(Weather.views(listOf(w), now, need).single(), now, UTC)
        assertEquals("Window 11:45–14:00", label(null))
        assertEquals("Window 11:45–14:00", label(rwT(d, 9)))
        assertEquals("Window 11:45–14:00 · passed 11:45–12:20 · from now 12:30–14:00", label(rwT(d, 12, 20)))
        assertEquals("Window 11:45–14:00 · passed 11:45–12:54 · missed", label(rwT(d, 12, 54)))
        assertEquals("Window 11:45–14:00 · passed", label(rwT(d, 15)))
    }

    @Test fun gymBHoursAndClosure() {
        val cfg = gh
        fun h(d: String) = GymHours.hoursFor(cfg, GymHours.GYM_2, java.time.LocalDate.parse(d))
        assertTrue(h("2027-03-02").isClosed)                                    // its own closure
        assertTrue(h("2027-03-15").isClosed)                                    // reopening-day closure
        assertEquals(7 * 60, h("2027-02-16").open); assertEquals(21 * 60, h("2027-02-16").close)   // Tue
        assertEquals(17 * 60, h("2027-02-19").close)                            // Fri
        assertTrue(h("2027-02-13").isClosed)                                    // Sat
        assertTrue("Gym B is closed on holidays", h("2027-03-23").isClosed)
        assertEquals("Gym B break hours", "08:00–18:00", h("2027-03-16").text())
        assertEquals(22 * 60 + 30, GymHours.hoursFor(cfg, GymHours.GYM_1, java.time.LocalDate.parse("2027-02-16")).close)
    }

    @Test fun motivationUsesYourOwnNumbersAndCitedStudies() {
        assertEquals("Your squat: e1RM 160 → 174 lb since 2 Sep (+9%) over 6 sessions.",
            Motivation.liftTrend(Gym.Lift.SQUAT, 160.0, 174.0, LocalDate.of(2026, 9, 2), 6))
        assertNull(Motivation.liftTrend(Gym.Lift.SQUAT, 160.0, 161.0, LocalDate.of(2026, 9, 2), 6))
        assertEquals("12 gym sessions in the last 4 weeks, up from 7 the 4 weeks before.", Motivation.gymVolume(12, 7))
        assertEquals("Fitness 52 → 56 in 4 weeks (+4): on target (+2 to +4).", Motivation.fitnessTrend(52.0, 56.0))
        assertTrue(Motivation.fitnessTrend(52.0, 53.0).contains("below target"))
        // every evidence line names its study (author and year)
        for (l in Motivation.GYM_WHY + Motivation.RUN_WHY) assertTrue(l.text, Regex("""\b(19|20)\d\d\b""").containsMatchIn(l.text))
    }

    @Test fun notificationsAreStaggeredUnlessTimeDependent() {
        val Q = NotifyQueue; val m = 60_000L; val t0 = 1_000_000_000L
        assertTrue("run windows, gym hours, the morning call and tap results go out at once", listOf(1, 7, 8, 21, 25, 62, 63).all { Q.urgent(it, false) })
        assertTrue("anything with an action button goes out at once", Q.urgent(72, true))
        assertFalse("Fitness trend, Week at risk, motivation and updates wait", listOf(2, 40, 72, 73, 82, 88).any { Q.urgent(it, false) })
        assertEquals("nothing sent: now", t0, Q.nextSlot(t0, emptyList()))
        assertEquals("10 min after a time-dependent one", t0 + 10 * m, Q.nextSlot(t0, listOf(NotifyQueue.Sent(t0, true))))
        assertEquals("queued ones 20 min apart", t0 + 15 * m, Q.nextSlot(t0, listOf(NotifyQueue.Sent(t0 - 5 * m, false))))
        assertEquals("two time-dependent ones over 10 min ago: free now", t0, Q.nextSlot(t0, listOf(NotifyQueue.Sent(t0 - 11 * m, true), NotifyQueue.Sent(t0 - 12 * m, true))))
        assertEquals("two in the last 10 min: wait for the older to age out", t0 + 9 * m, Q.nextSlot(t0, listOf(NotifyQueue.Sent(t0 - 1 * m, true), NotifyQueue.Sent(t0 - 25 * m, false), NotifyQueue.Sent(t0 - 2 * m, true))))
        val a = NotifyQueue.Item("daily", 73, "Week at risk", "old", "STREAKS", "2026-12-08")
        val b = NotifyQueue.Item("daily", 72, "Fitness trend", "x", "WEEK", "2026-12-08")
        val q = Q.enqueue(Q.enqueue(listOf(a), b), a.copy(text = "new"))
        assertEquals("a newer notice replaces the queued one in its place", listOf(73, 72), q.map { it.id })
        assertEquals("new", q.first().text)
        assertEquals("yesterday's Week at risk is not sent today", listOf(72), Q.fresh(q.map { if (it.id == 73) it.copy(day = "2026-12-07") else it }, "2026-12-08").map { it.id })
        val old = q.map { it.copy(day = "2026-12-07") }
        assertEquals("the Fitness trend is still right the next morning", listOf(72), Q.fresh(old, "2026-12-08").map { it.id })
        assertTrue("two days late: only in the list", Q.fresh(old, "2026-12-09").isEmpty())
        assertEquals("one with an Undo always comes", 1, Q.fresh(listOf(old.first().copy(undo = "fix:a")), "2026-12-08").size)
        assertTrue(Q.lateText(old.first()).let { it.startsWith("Not sent in time") && it.endsWith("new") })
    }

    @Test fun undoneBikeIsRemovedAtSevenOnly() {
        fun ev(id: Long, type: String, paired: String? = null) = JSONObject().put("id", id).put("category", "WORKOUT").put("type", type).put("name", "15'x2 Easy Bike")
            .apply { if (paired != null) put("paired_activity_id", paired) else put("paired_activity_id", JSONObject.NULL) }
        val day = listOf(ev(1, "Ride"), ev(2, "Run"), ev(3, "VirtualRide"), ev(4, "Ride", "i123"))
        assertTrue("before 19:00 nothing goes", BikeDrop.toDelete(day, rideDone = false, hour = 18).isEmpty())
        assertEquals("at 19:00 only planned, unpaired rides go", listOf(1L, 3L), BikeDrop.toDelete(day, rideDone = false, hour = 19).map { it.getLong("id") })
        assertTrue("a ride done today keeps everything", BikeDrop.toDelete(day, rideDone = true, hour = 20).isEmpty())
        assertTrue("the removal notice and the undo result go out at once", NotifyQueue.urgent(66, false) && NotifyQueue.urgent(68, false))
    }

    @Test fun automaticIntervalsChangesComeWithUndo() {
        fun rec(id: String, at: Long, why: FixLog.Why, kind: FixLog.Kind = FixLog.Kind.EVENT, undone: Boolean = false, batch: String? = null,
                after: JSONObject = JSONObject().put("icu_training_load", 5)) =
            FixLog.Rec(id, at, "2026-12-09", why, kind, "1", "t", JSONObject(), after, undone, batch)
        val recs = listOf(rec("a", 100, FixLog.Why.GYM_FIX), rec("b", 50, FixLog.Why.PAIRING), rec("c", 120, FixLog.Why.PLANNED_LOAD, undone = true),
            rec("d", 130, FixLog.Why.LOAD_FILL, batch = "x"), rec("e", 140, FixLog.Why.GYM_ROLL), rec("f", 150, FixLog.Why.DUPLICATE, FixLog.Kind.ACTIVITY_DELETED),
            rec("g", 160, FixLog.Why.RUN_TARGETS), rec("h", 170, FixLog.Why.GYM_FIX, after = JSONObject().put("name", "Gym · Squat")),
            rec("i", 180, FixLog.Why.PAIRING, after = JSONObject().put("paired_event_id", 7).put("name", "x")))
        assertEquals("run-side changes to load/time/date only: no notice for gym fixes, renames or pairing", listOf("g"), IcuUndo.pending(recs, since = 60).map { it.id })
        assertEquals("fix:a,g", IcuUndo.fix(listOf("a", "g")))
        val q = NotifyQueue.enqueue(emptyList(), NotifyQueue.Item("daily", 65, "Gym moved", "x", "GYM", "2026-12-09", undo = "fix:a"))
        assertEquals("a queued notice keeps its Undo", "fix:a", q.single().undo)
    }

    // ---- intervals.icu's per-sport weighting (athlete setting icu_type_settings) and the gym copies

    private val myFactors = LoadFactors.parse(org.json.JSONArray(
        """[{"type":"WeightTraining","ctlFactor":0.5,"atlFactor":0.3},{"type":"Walk","ctlFactor":0.8,"atlFactor":0.1}]"""))

    @Test fun loadIsWeightedPerSportLikeIntervals() {
        // Wed 9 Dec as intervals.icu has it: run 53 + gym 5 + walk 7 → Fitness load 61.1, Fatigue load 55.2
        val d = "2026-12-09"
        val day = listOf(Workout("Run", "Run", 3600, 53, 0.0, WorkoutStatus.PLANNED, d), Workout("Gym", "WeightTraining", 1800, 5, 0.0, WorkoutStatus.PLANNED, d),
            Workout("Walk", "Walk", 2400, 7, 0.0, WorkoutStatus.PLANNED, d))
        assertEquals(61.1, day.sumOf { LoadFactors.fit(it, myFactors) }, 1e-9)
        assertEquals(55.2, day.sumOf { LoadFactors.fat(it, myFactors) }, 1e-9)
        assertEquals("types not in the setting count in full", 1.0, LoadFactors.of("Run", myFactors).ctl, 0.0)
        val old = LoadFactors.current
        try {
            LoadFactors.current = myFactors
            assertEquals("each session rounded, then added, as intervals.icu's day and week Load do: 53 + 3 + 6", 62, LoadFactors.sum(day))
        } finally { LoadFactors.current = old }
    }

    @Test fun stravaGymStubGetsItsHeartRateLoadSoTheCopyStaysAtZero() {
        // Wed 2 Dec: intervals.icu's day Load 43 (run 33 + walk 5×0.8 + copy 5×0.5 + Strava gym 6×0.5); the API shows the Strava session empty
        val d = "2026-12-02"
        val items = listOf(
            Workout("Run", "Run", 3293, 33, 0.0, WorkoutStatus.DONE, d, activityId = "i2"),
            Workout("Walk", "Walk", 1101, 5, 0.0, WorkoutStatus.DONE, d, activityId = "i3"),
            Workout("Gym · Isometric", "WeightTraining", 974, 5, 0.0, WorkoutStatus.DONE, d, activityId = "i218888879", plannedLoad = 5),
            Workout("", "", 0, 0, 0.0, WorkoutStatus.DONE, d, activityId = "21209086804"),
        )
        val fixed = LoadTotals.reconcile(items, mapOf(d to LoadTotals.Tot(43, 6319)), factors = myFactors)
        val strava = GymLink.stravaGymLoad(fixed, d)
        assertTrue("the Strava session has its heart-rate load ()", strava in 5..8)
        assertEquals("so the copy goes back to 0", 0, GymLink.copyLoadDecision(5, 5, strava, true))
        // with the copy at 0 intervals.icu has 40: the Strava session is 6
        val after = items.map { if (it.activityId == "i218888879") it.copy(load = 0) else it }
        assertEquals(6, GymLink.stravaGymLoad(LoadTotals.reconcile(after, mapOf(d to LoadTotals.Tot(40, 6319)), factors = myFactors), d))
        // a Hevy session without heart rate (Strava at 0): nothing left over, so the planned load goes on the copy
        val noHr = listOf(Workout("Run", "Run", 3843, 41, 0.0, WorkoutStatus.DONE, "2026-12-04", activityId = "i9"),
            Workout("Gym", "WeightTraining", 1282, 0, 0.0, WorkoutStatus.DONE, "2026-12-04", activityId = "i10", plannedLoad = 5),
            Workout("", "", 0, 0, 0.0, WorkoutStatus.DONE, "2026-12-04", activityId = "21231183216"))
        val s0 = GymLink.stravaGymLoad(LoadTotals.reconcile(noHr, mapOf("2026-12-04" to LoadTotals.Tot(41, 5576)), factors = myFactors), "2026-12-04")
        assertEquals(0, s0)
        assertEquals(5, GymLink.copyLoadDecision(0, 5, s0, true))
    }

    @Test fun todaysIntervalsValuesAlreadyCountTodaysPlanAndAreNotAddedTwice() {
        val today = LocalDate.of(2026, 12, 9)
        val k = 1 - Math.exp(-1.0 / 42)
        // intervals.icu's row for today already holds today's planned 53-load run
        val days = (10 downTo 1).map { Day(today.minusDays(it.toLong()).toString(), 57.0, 58.0) } + Day(today.toString(), 57.2959, 58.3319)
        val run = Workout("60m", "Run", 3600, 53, 0.0, WorkoutStatus.PLANNED, today.toString())
        var c = 57.2959
        val proj = (1..20).map { i -> c += (50 - c) * k; Day(today.plusDays(i.toLong()).toString(), c, 58.0) }
        val s = Snapshot(0, today.toString(), days, listOf(run), listOf(run), 0, emptyList(), proj)
        val sr = WhatIf.simulate(s, today, WhatIf.baseLoads(s, today), today.plusDays(20))!!
        assertEquals("today stays intervals.icu's own", 57.2959, sr.ctlOn(today)!!, 1e-6)
        assertEquals(proj.last().ctl, sr.ctlOn(today.plusDays(20))!!, 0.05)
        assertEquals("end-of-today Form is today's row", FormCalc.of(57.2959, 58.3319), Verdict.endOfTodayForm(s)!!, 1e-9)
        // skipping today's run takes it out once
        val alt = WhatIf.simulate(s, today, WhatIf.baseLoads(s, today) + (today to 0.0), today.plusDays(20))!!
        assertEquals(57.2959 - 53 * k, alt.ctlOn(today)!!, 1e-6)
    }

    @Test fun onlyPlannedSessionsCanBeRemovedFromToday() {
        val planned = Workout("Gym · Isometric", "WeightTraining", 1200, 5, 0.0, WorkoutStatus.PLANNED, "2026-12-09", eventId = 7L)
        assertTrue(DayRemove.removable(planned))
        assertFalse("a done session is never removed", DayRemove.removable(planned.copy(status = WorkoutStatus.DONE, activityId = "i1")))
        assertFalse("nothing on the calendar to remove", DayRemove.removable(planned.copy(eventId = null)))
    }

    // ---- Workout steps: kinds from the plan, marked by hand

    /** Warm-up, 6 x (5' work / 30" rec), cool-down: 14 laps. The recoveries are planned lower than the work, yet close (75–85 % vs 90–95 %). */
    private fun sixRepsRaw(recW: Double = 330.0, workW: Double = 250.0): org.json.JSONObject {
        val segs = mutableListOf(Seg("REC", 600, 200.0))
        repeat(6) { segs += Seg("WORK", 300, workW); segs += Seg("REC", 30, recW) }
        segs += Seg("REC", 600, 200.0)
        return buildRaw(segs, listOf(pw(55, 70, 600).put("warmup", true), grp(6, pw(90, 95, 300), pw(75, 85, 30)), pw(55, 70, 600).put("cooldown", true)), name = "6 x 5' threshold")
    }

    @Test fun stepKindsComeFromThePlan() {
        // a recovery run at high power and weak work reps: the kinds still follow the plan
        val det = WorkoutDetail.fromRaw(sixRepsRaw(recW = 330.0, workW = 250.0), null)
        assertEquals(14, det.steps.size)
        val want = listOf(WorkoutDetail.Kind.WARMUP) + List(6) { listOf(WorkoutDetail.Kind.WORK, WorkoutDetail.Kind.RECOVERY) }.flatten() + listOf(WorkoutDetail.Kind.COOLDOWN)
        assertEquals(want, det.steps.map { it.kind })
        assertEquals(listOf(2, 4, 6, 8, 10, 12), det.steps.filter { it.isWork }.map { it.index })
        assertEquals(6, det.work!!.count)
        assertTrue(det.steps.none { it.marked })
        // the plan alone: higher target in the repeat block is work, lower is recovery, even when the recovery is above 75 % of the hardest step
        val plan = WorkoutDetail.flattenPlan(org.json.JSONObject().put("steps", org.json.JSONArray()
            .put(pw(55, 70, 600).put("warmup", true)).put(grp(6, pw(90, 95, 300), pw(75, 85, 30))).put(pw(55, 70, 600).put("cooldown", true))), 350.0)
        assertEquals(WorkoutDetail.Kind.RECOVERY, plan[2].kind); assertEquals(WorkoutDetail.Kind.WORK, plan[1].kind)
        // plan text cues and unflagged ends: easy first step = warm-up, last easy step after the main set = cool-down, "test" = test
        fun txt(t: String, lo: Int, hi: Int, d: Int) = pw(lo, hi, d).put("text", t)
        val cued = WorkoutDetail.flattenPlan(org.json.JSONObject().put("steps", org.json.JSONArray()
            .put(pw(50, 65, 600)).put(grp(3, pw(90, 95, 600), pw(40, 60, 120))).put(txt("Recovery jog", 80, 85, 300)).put(txt("3 min test", 110, 120, 180)).put(pw(50, 65, 600))), 350.0)
        assertEquals(listOf(WorkoutDetail.Kind.WARMUP, WorkoutDetail.Kind.WORK, WorkoutDetail.Kind.RECOVERY, WorkoutDetail.Kind.WORK, WorkoutDetail.Kind.RECOVERY, WorkoutDetail.Kind.WORK, WorkoutDetail.Kind.RECOVERY, WorkoutDetail.Kind.RECOVERY, WorkoutDetail.Kind.TEST, WorkoutDetail.Kind.COOLDOWN), cued.map { it.kind })
    }

    @Test fun markedStepOverridesKindAndRenumbersWork() {
        val raw = sixRepsRaw()
        // the first recovery (step 3) marked as work: seven work steps, step 3 is the second one
        val det = WorkoutDetail.fromRaw(raw, null, overrides = mapOf(3 to WorkoutDetail.Kind.WORK))
        assertEquals(WorkoutDetail.Kind.WORK, det.steps[2].kind); assertTrue(det.steps[2].marked)
        assertEquals(7, det.work!!.count)
        assertEquals(listOf(2, 3, 4, 6, 8, 10, 12), det.steps.filter { it.isWork }.map { it.index })
        assertEquals(1, det.steps.count { it.marked })
        // a work rep marked as recovery drops out of the work summary; the warm-up marked as a test shows up as one
        val det2 = WorkoutDetail.fromRaw(raw, null, overrides = mapOf(2 to WorkoutDetail.Kind.RECOVERY, 1 to WorkoutDetail.Kind.TEST))
        assertEquals(5, det2.work!!.count); assertEquals(1, det2.tests.size)
        assertEquals(WorkoutDetail.Kind.RECOVERY, det2.steps[1].kind)
        // an override beats the power heuristics too (no plan here)
        val noPlan = buildRaw(listOf(Seg("WORK", 300, 300.0), Seg("REC", 120, 150.0)), emptyList())
        assertEquals(listOf(WorkoutDetail.Kind.WORK, WorkoutDetail.Kind.RECOVERY), WorkoutDetail.fromRaw(noPlan, null).steps.map { it.kind })
        assertEquals(listOf(WorkoutDetail.Kind.RECOVERY, WorkoutDetail.Kind.WORK), WorkoutDetail.fromRaw(noPlan, null, overrides = mapOf(1 to WorkoutDetail.Kind.RECOVERY, 2 to WorkoutDetail.Kind.WORK)).steps.map { it.kind })
    }

    @Test fun clearingAMarkRestoresThePlanKind() {
        val raw = sixRepsRaw()
        StepMarks.set(ctx, "t1", 3, WorkoutDetail.Kind.WORK); StepMarks.set(ctx, "t1", 5, WorkoutDetail.Kind.TEST); StepMarks.set(ctx, "other", 3, WorkoutDetail.Kind.COOLDOWN)
        assertEquals(mapOf(3 to WorkoutDetail.Kind.WORK, 5 to WorkoutDetail.Kind.TEST), StepMarks.forActivity(ctx, "t1"))
        assertEquals(WorkoutDetail.Kind.WORK, WorkoutDetail.fromRaw(raw, null, overrides = StepMarks.forActivity(ctx, "t1")).steps[2].kind)
        StepMarks.set(ctx, "t1", 3, null); StepMarks.set(ctx, "t1", 5, null)
        assertTrue(StepMarks.forActivity(ctx, "t1").isEmpty())
        assertEquals(mapOf(3 to WorkoutDetail.Kind.COOLDOWN), StepMarks.forActivity(ctx, "other"))   // other activities keep their marks
        val det = WorkoutDetail.fromRaw(raw, null, overrides = StepMarks.forActivity(ctx, "t1"))
        assertEquals(WorkoutDetail.Kind.RECOVERY, det.steps[2].kind); assertEquals(6, det.work!!.count); assertTrue(det.steps.none { it.marked })
        // unreadable storage means no marks
        assertTrue(StepMarks.parse("not json").isEmpty()); assertTrue(StepMarks.parse(null).isEmpty())
    }

    @Test fun noPlanKeepsTheOldGuesses() {
        // no planned steps: interval type and power against CP decide
        val noPlan = buildRaw(listOf(Seg("WORK", 300, 300.0), Seg("REC", 120, 150.0), Seg("REC", 120, 250.0)), emptyList())
        assertEquals(listOf(WorkoutDetail.Kind.WORK, WorkoutDetail.Kind.RECOVERY, WorkoutDetail.Kind.RECOVERY), WorkoutDetail.fromRaw(noPlan, null).steps.map { it.kind })
        // a plan that can't be lined up with the laps at all (3 planned 30 min steps, 4 laps of 1 min): guessed as well
        val odd = buildRaw(listOf(Seg("WORK", 60, 300.0), Seg("REC", 60, 150.0), Seg("WORK", 60, 300.0), Seg("REC", 60, 150.0)),
            listOf(pw(90, 95, 1800), pw(90, 95, 1800), pw(90, 95, 1800)))
        assertEquals(listOf(WorkoutDetail.Kind.WORK, WorkoutDetail.Kind.RECOVERY, WorkoutDetail.Kind.WORK, WorkoutDetail.Kind.RECOVERY), WorkoutDetail.fromRaw(odd, null).steps.map { it.kind })
    }

    // ---- review fixes: safe writes and undo, faster refresh, one load model

    private class MemKv : BikeKv {
        val m = HashMap<String, String?>()
        @Synchronized override fun get(key: String): String? = m[key]
        @Synchronized override fun commit(vararg values: Pair<String, String?>): Boolean { for ((k, v) in values) if (v == null) m.remove(k) else m[k] = v; return true }
    }

    private class FakeBike(val events: MutableList<JSONObject>, val ridden: Boolean = false) : BikeApi {
        @Volatile var reads = 0
        val deleted = java.util.Collections.synchronizedList(ArrayList<Long>())
        var failDelete = setOf<Long>(); var failRestore = setOf<Long>()
        override fun bikeDay(date: String): Pair<List<JSONObject>, Boolean> { reads++; return events.toList() to ridden }
        override fun delete(eventId: Long) { if (eventId in failDelete) throw java.io.IOException("down"); deleted += eventId; events.removeAll { it.getLong("id") == eventId } }
        override fun restore(saved: JSONObject): Long {
            val id = saved.getLong("id"); if (id in failRestore) throw java.io.IOException("down")
            events += JSONObject(saved.toString()).put("id", id + 1000); return id + 1000
        }
        override fun exists(eventId: Long) = events.any { it.getLong("id") == eventId }
    }

    private fun bike(id: Long, start: String = "2026-12-10T07:00:00") = JSONObject().put("id", id).put("category", "WORKOUT").put("type", "Ride")
        .put("name", "Easy Bike $id").put("start_date_local", start).put("moving_time", 3600).put("paired_activity_id", JSONObject.NULL)

    @Test fun bikeClaimStopsASecondRunAndRestoreKeepsFailedEntries() {
        val kv = MemKv(); val api = FakeBike(mutableListOf(bike(1), bike(2)))
        val now = java.time.LocalDateTime.of(2026, 12, 10, 19, 5); val day = now.toLocalDate()
        // four overlapping runs: exactly one gets the day, the others read and write nothing
        val results = java.util.Collections.synchronizedList(ArrayList<BikeCore.Outcome?>())
        (1..4).map { Thread { results += BikeCore.run(kv, api, now, 1000L) } }.also { ts -> ts.forEach { it.start() }; ts.forEach { it.join() } }
        assertEquals(1, results.count { it != null }); assertEquals(1, api.reads)
        assertEquals(listOf(1L, 2L), api.deleted.sorted())
        // a later run the same day finds it checked and does nothing (it would have overwritten the saved list with an empty one before)
        val later = FakeBike(mutableListOf())
        assertNull(BikeCore.run(kv, later, now.plusMinutes(60), 9_000_000L)); assertEquals(0, later.reads)
        assertEquals("both events are saved in full", listOf(1L, 2L), BikeCore.saved(kv, day).map { it.id }.sorted())
        assertEquals("Easy Bike 1", BikeCore.saved(kv, day).first { it.id == 1L }.event.getString("name"))
        // Restore: event 2 fails, so only event 1 is cleared; 2 stays for the next tap
        api.failRestore = setOf(2L)
        val r1 = BikeCore.restore(kv, api, day)
        assertEquals(1, r1.restored); assertEquals(1, r1.failed); assertFalse(r1.nothing)
        assertEquals(listOf(2L), BikeCore.saved(kv, day).map { it.id })
        api.failRestore = emptySet()
        val r2 = BikeCore.restore(kv, api, day)
        assertEquals(1, r2.restored); assertEquals(0, r2.failed)
        assertTrue(BikeCore.saved(kv, day).isEmpty()); assertTrue(BikeCore.restore(kv, api, day).nothing)
        // an event that is still on the calendar (killed between saving and deleting) is not created twice
        val kv2 = MemKv(); val live = FakeBike(mutableListOf(bike(5)))
        assertTrue(BikeCore.save(kv2, day, bike(5)))
        assertEquals(1, BikeCore.restore(kv2, live, day).restored); assertEquals(1, live.events.size)
    }

    @Test fun bikeRestoreWorksAfterMidnightForSevenDays() {
        val kv = MemKv(); val api = FakeBike(mutableListOf(bike(7)))
        val now = java.time.LocalDateTime.of(2026, 12, 10, 21, 0)
        assertEquals(1, BikeCore.run(kv, api, now, 1L)!!.deleted.size)
        val nextDay = now.toLocalDate().plusDays(1)
        assertEquals("still there after midnight", listOf(7L), BikeCore.saved(kv, nextDay).map { it.id })
        assertEquals(1, BikeCore.restore(kv, api, nextDay).restored)
        // not restored: kept for 7 days, then dropped
        val kv2 = MemKv(); assertTrue(BikeCore.save(kv2, now.toLocalDate(), bike(8)))
        assertEquals(1, BikeCore.saved(kv2, now.toLocalDate().plusDays(7)).size)
        assertTrue(BikeCore.saved(kv2, now.toLocalDate().plusDays(8)).isEmpty())
        // the single-day list older versions kept is picked up too
        val kv3 = MemKv(); kv3.commit("deleted_day" to "2026-12-09", "deleted" to org.json.JSONArray().put(bike(9)).toString())
        assertEquals(listOf(9L), BikeCore.saved(kv3, now.toLocalDate()).map { it.id }); assertNull(kv3.get("deleted_day"))
    }

    @Test fun bikeGraceKeepsRecentOrRiddenSessions() {
        val kv = MemKv(); val api = FakeBike(mutableListOf(bike(1, "2026-12-10T18:00:00"), bike(2, "2026-12-10T20:30:00"), bike(3, "2026-12-10T07:00:00")))
        val at1905 = java.time.LocalDateTime.of(2026, 12, 10, 19, 5)
        val a = BikeCore.run(kv, api, at1905, 1L)!!
        assertEquals("only the morning ride goes at 19:05", listOf(3L), a.deleted.map { it.getLong("id") }); assertEquals(2, a.held)
        assertNull("not final while rides are held back: the claim is released", kv.get("claim")); assertNull(kv.get("checked"))
        // 19:35: the 18:00 ride started 95 minutes ago, the 20:30 one has not started
        val b = BikeCore.run(kv, api, at1905.plusMinutes(30), 1L)!!
        assertEquals(listOf(1L), b.deleted.map { it.getLong("id") }); assertEquals(1, b.held)
        // 22:05: both are long past
        assertEquals(listOf(2L), BikeCore.run(kv, api, at1905.plusHours(3), 1L)!!.deleted.map { it.getLong("id") }); assertEquals("2026-12-10", kv.get("checked"))
        // a ride was done (any ride type, synced late): nothing goes
        val kv2 = MemKv(); val done = FakeBike(mutableListOf(bike(4)), ridden = true)
        assertEquals(0, BikeCore.run(kv2, done, at1905, 1L)!!.deleted.size); assertTrue(done.deleted.isEmpty()); assertEquals("2026-12-10", kv2.get("checked"))
        assertTrue(BikeCore.isRide("VirtualRide") && BikeCore.isRide("EBikeRide") && !BikeCore.isRide("Run"))
        // before 19:00 nothing is read at all; a failed delete is not saved and is tried again
        val kv3 = MemKv(); val early = FakeBike(mutableListOf(bike(5)))
        assertNull(BikeCore.run(kv3, early, java.time.LocalDateTime.of(2026, 12, 10, 18, 59), 1L)); assertEquals(0, early.reads)
        early.failDelete = setOf(5L)
        val f = BikeCore.run(kv3, early, at1905, 1L)!!
        assertEquals(1, f.failed); assertTrue(BikeCore.saved(kv3, at1905.toLocalDate()).isEmpty()); assertNull(kv3.get("checked"))
        early.failDelete = emptySet()
        assertEquals(1, BikeCore.run(kv3, early, at1905.plusMinutes(5), 1L)!!.deleted.size)
        // a run that died holding the claim stops blocking after ten minutes
        val kv4 = MemKv(); assertTrue(BikeCore.claim(kv4, "2026-12-10", 1000L))
        assertFalse(BikeCore.claim(kv4, "2026-12-10", 2000L)); assertTrue(BikeCore.claim(kv4, "2026-12-10", 1000L + BikeCore.CLAIM_TTL_MS + 1))
    }

    @Test fun negativeCacheStopsReAskingForDaysWithoutValues() {
        val today = LocalDate.of(2026, 12, 10); val day = today.minusDays(10); val t0 = 1_800_000_000_000L; val d = 24L * 3600_000L
        assertTrue("never asked: ask", DayCache.shouldAsk(day, today, null, t0))
        val m = DayCache.withMisses(emptyMap(), listOf(day.toString()), t0)
        assertFalse("asked 6 days ago and nothing there: not again", DayCache.shouldAsk(day, today, m[day.toString()], t0 + 6 * d))
        assertTrue("after 7 days it may be asked once more", DayCache.shouldAsk(day, today, m[day.toString()], t0 + 7 * d))
        val old = today.minusDays(100).toString()
        val once = DayCache.withMisses(emptyMap(), listOf(old), t0)
        assertTrue(DayCache.shouldAsk(LocalDate.parse(old), today, once[old], t0 + 8 * d))
        val twice = DayCache.withMisses(once, listOf(old), t0 + 8 * d)
        assertFalse("older than 60 days and asked twice: never again", DayCache.shouldAsk(LocalDate.parse(old), today, twice[old], t0 + 400 * d))
        assertTrue("a day under 60 days old is still retried", DayCache.shouldAsk(day, today, DayCache.Miss(t0, 5), t0 + 8 * d))
        assertEquals(2, DayCache.decodeMisses(DayCache.encodeMisses(twice))[old]!!.count)
        assertTrue(DayCache.decodeMisses("not json").isEmpty())
        // finished days' totals: only today and yesterday are fetched again
        assertTrue(DayCache.finished(today.minusDays(2), today)); assertFalse(DayCache.finished(today.minusDays(1), today)); assertFalse(DayCache.finished(today, today))
        val tot = mapOf("2026-12-07" to LoadTotals.Tot(73, 4170, listOf(LoadTotals.Cat("Run", 1, 70, 4000), LoadTotals.Cat("Workout", 1, 3, 170))))
        assertTrue("kept by an older version, without the split per sport: asked again", DayCache.decodeTotals("""{"2026-12-07":[73,4170]}""").isEmpty())
        assertEquals(tot, DayCache.decodeTotals(DayCache.encodeTotals(tot)))
    }

    @Test fun readsGetABurstThenFourASecondWritesKeepTheirGap() {
        var clock = 0L; var slept = 0L
        val b = Pacing.Bucket(8, 4.0, now = { clock }, sleep = { slept += it; clock += it })
        repeat(8) { assertEquals(0L, b.acquire()) }                 // the burst
        assertEquals(250L, b.acquire())                             // then 4 a second
        assertEquals(250L, b.acquire())
        clock += 10_000; slept = 0
        repeat(8) { assertEquals("refilled after a pause", 0L, b.acquire()) }
        b.holdOff(3000); assertEquals("a 429 holds every reader", 3000L, b.acquire())
        // writes: still at most 2 a second
        var wc = 0L; val t = Pacing.Throttle(500, now = { wc }, sleep = { wc += it })
        assertEquals(0L, t.acquire()); assertEquals(500L, t.acquire())
    }

    @Test fun deleteTreatsNotFoundAsDone() {
        val srv = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        val th = Thread {
            while (!srv.isClosed) {
                val s = runCatching { srv.accept() }.getOrNull() ?: break
                s.use { c ->
                    val r = c.getInputStream().bufferedReader()
                    while (true) { val l = r.readLine() ?: break; if (l.isEmpty()) break }
                    c.getOutputStream().apply { write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); flush() }
                }
            }
        }.apply { isDaemon = true; start() }
        try {
            Net.offline = false
            val url = "http://127.0.0.1:${srv.localPort}/api/v1/athlete/0/events/5"
            val creds = Credentials("0", "testkey123")
            assertEquals("already gone counts as deleted", "", IcuHttp.request(creds, "DELETE", url, okOn404 = true))
            val err = runCatching { IcuHttp.request(creds, "DELETE", url) }.exceptionOrNull()
            assertTrue("without the flag a 404 is an error: $err", err is java.io.IOException)
        } finally { Net.offline = true; srv.close(); th.join(1000) }
    }

    @Test fun fixLogSurvivesATornFileAndNeverOverwritesIt() {
        val dir = java.io.File(ctx.filesDir, "fixlog-test").apply { deleteRecursively(); mkdirs() }
        val f = java.io.File(dir, "x.json")
        SafeFile.write(f, org.json.JSONArray().put(JSONObject().put("id", "a")))
        SafeFile.write(f, org.json.JSONArray().put(JSONObject().put("id", "a")).put(JSONObject().put("id", "b")))
        assertEquals(2, SafeFile.read(f).array!!.length())
        f.writeText("[{\"id\":\"a\",\"x")                              // torn by a kill
        val r = SafeFile.read(f)
        assertTrue(r.recoveredFromBackup); assertEquals("the last good copy", 1, r.array!!.length())
        SafeFile.write(f, org.json.JSONArray().put(JSONObject().put("id", "c")))   // a torn main file does not replace the good backup
        assertEquals("c", SafeFile.read(f).array!!.getJSONObject(0).getString("id")); assertFalse(SafeFile.read(f).recoveredFromBackup)
        // damaged with no backup: unreadable, not empty
        val g = java.io.File(dir, "y.json"); g.writeText("{{")
        assertNull(SafeFile.read(g).array); assertTrue(SafeFile.read(g).damaged)
        assertTrue("nothing there yet is simply empty", SafeFile.read(java.io.File(dir, "none.json")).array!!.length() == 0)

        // the real log
        val file = java.io.File(ctx.filesDir, "fixes.json"); file.delete(); java.io.File(file.path + ".bak").delete()
        fun rec(id: String) = FixLog.Rec(id, 1L, "2026-12-10", FixLog.Why.GYM_FIX, FixLog.Kind.NOTE, "", id, null, null, note = id)
        FixLog.add(ctx, rec("a")); FixLog.add(ctx, rec("b"))
        file.writeText("[{\"id\":")
        assertEquals("recovered from the backup, not read as empty", listOf("a"), FixLog.all(ctx).map { it.id })
        FixLog.add(ctx, rec("c"))
        assertEquals(listOf("a", "c"), FixLog.all(ctx).map { it.id })
        file.writeText("garbage"); java.io.File(file.path + ".bak").writeText("garbage")
        assertTrue(FixLog.all(ctx).isEmpty())
        FixLog.add(ctx, rec("d"))
        assertEquals(listOf("d"), FixLog.all(ctx).map { it.id })
        assertTrue("the damaged file is kept aside", ctx.filesDir.listFiles()!!.any { it.name.startsWith("fixes.json.damaged-") })
    }

    @Test fun aWriteIsRecordedBeforeItGoesOut() {
        java.io.File(ctx.filesDir, "fixes.json").delete(); java.io.File(ctx.filesDir, "fixes.json.bak").delete()
        fun rec(id: String) = FixLog.Rec(id, 1L, "2026-12-10", FixLog.Why.GYM_FIX, FixLog.Kind.ACTIVITY, "act-$id", "t", JSONObject().put("name", "a"), JSONObject().put("name", "b"))
        val seenPending = ArrayList<Boolean>()
        val v = FixWrite.recorded(ctx, rec("ok")) { seenPending += FixLog.all(ctx).single { it.id == "ok" }.pending; 5 }
        assertEquals(5, v); assertEquals(listOf(true), seenPending)
        assertFalse("confirmed after the write", FixLog.all(ctx).single { it.id == "ok" }.pending)
        // refused by intervals.icu: nothing changed, so no record stays
        assertTrue(runCatching { FixWrite.recorded(ctx, rec("no")) { throw java.io.IOException("intervals.icu returned HTTP 422") } }.isFailure)
        assertTrue(FixLog.all(ctx).none { it.id == "no" })
        // the connection dropped: unknown, so the record stays (pending) and Undo can still put the values back
        assertTrue(runCatching { FixWrite.recorded(ctx, rec("maybe")) { throw java.net.SocketTimeoutException("timeout") } }.isFailure)
        assertTrue(FixLog.all(ctx).single { it.id == "maybe" }.pending); assertTrue(FixLog.all(ctx).single { it.id == "maybe" }.undoable)
        // a removed activity with its fields saved can be put back; one logged by an older version cannot
        val saved = JSONObject().put("name", "Workout").put("type", "").put("start_date_local", "2026-12-09T08:00:00").put("moving_time", 0)
        val del = FixLog.Rec("d1", 1L, "2026-12-09", FixLog.Why.DUPLICATE, FixLog.Kind.ACTIVITY_DELETED, "i1", "Hevy placeholder", saved, null)
        assertTrue(del.recreatable); assertTrue(del.undoable); assertFalse(del.cannotUndo)
        assertTrue(FixLog.describe(del).contains("Undo adds it back"))
        val old = FixLog.Rec("d2", 1L, "2026-12-09", FixLog.Why.DUPLICATE, FixLog.Kind.ACTIVITY_DELETED, "i2", "x", JSONObject().put("name", "x"), null)
        assertFalse(old.undoable); assertTrue(old.cannotUndo)
        assertTrue(UndoWindow.valid("2026-12-10", LocalDate.of(2026, 12, 17))); assertFalse(UndoWindow.valid("2026-12-10", LocalDate.of(2026, 12, 18))); assertFalse(UndoWindow.valid("nope"))
    }

    @Test fun oneLoadModelMatchesIntervalsIcu() {
        // intervals.icu 9 Dec: Fitness 57.2959, load 78.5 -> 57.794827 the next day
        val next = LoadModel.step(57.2959, 60.0, 78.5, 78.5)
        assertEquals("input is rounded to 4 places", 57.794827, next.first, 1e-4)
        assertEquals(1 - Math.exp(-1.0 / 42), LoadModel.K_FITNESS, 1e-12); assertEquals(1 - Math.exp(-1.0 / 7), LoadModel.K_FATIGUE, 1e-12)
        assertEquals(60.0 + (78.5 - 60.0) * LoadModel.K_FATIGUE, next.second, 1e-9)
        // every user of the model agrees: a week of rest in FitnessPlan is exp(-7/42) of Fitness
        assertEquals(50.0 * Math.exp(-7.0 / 42) - 50.0 * Math.exp(-1.0), FitnessPlan.formAfterWeek(50.0, 50.0, 0.0), 1e-9)
        // the weekly load that holds Fitness steady is the same load every day
        assertEquals(350.0, FitnessPlan.weeklyLoadFor(50.0, 0.0), 1e-6)
        val w = FitnessPlan.weeklyLoadFor(50.0, 4.0) / 7
        var c = 50.0; repeat(7) { c = LoadModel.stepFitness(c, w) }
        assertEquals(54.0, c, 1e-6)
    }

    @Test fun restoreCopiesEveryWritableEventField() {
        val ev = JSONObject().put("id", 99L).put("athlete_id", "i1").put("uid", "u").put("category", "WORKOUT").put("type", "Ride").put("name", "Easy Bike")
            .put("description", "- 30m 55%").put("start_date_local", "2026-12-10T07:00:00").put("end_date_local", "2026-12-10T08:00:00").put("moving_time", 3600)
            .put("workout_doc", JSONObject().put("steps", org.json.JSONArray())).put("icu_training_load", 40).put("distance", 20000.0).put("indoor", true)
            .put("color", "#ff0000").put("target", "POWER").put("carbs_per_hour", 60).put("tags", org.json.JSONArray().put("base"))
            .put("paired_activity_id", "i77").put("icu_ctl", 55.5).put("icu_atl", 60.1).put("icu_intensity", 70.0).put("updated", "2026-12-09T10:00:00Z").put("created", "x")
            .put("sub_type", JSONObject.NULL).put("hide_from_athlete", false)
        val b = EventFields.restoreBody(ev)
        for (k in listOf("category", "type", "name", "description", "start_date_local", "end_date_local", "moving_time", "workout_doc", "icu_training_load",
            "distance", "indoor", "color", "target", "carbs_per_hour", "tags", "hide_from_athlete")) assertTrue("$k is copied", b.has(k))
        for (k in listOf("id", "athlete_id", "uid", "paired_activity_id", "icu_ctl", "icu_atl", "icu_intensity", "updated", "created", "sub_type")) assertFalse("$k is not", b.has(k))
        assertEquals(3600, b.getInt("moving_time")); assertEquals("- 30m 55%", b.getString("description"))
    }
}
