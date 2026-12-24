package dev.subt.trainingwidget

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The workout page build: Test heart-rate scale, automatic Test steps, "Merge with next lap", running-only cadence, marks that follow their lap, one-line cards. Made-up numbers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WorkoutPageBuildTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    // ---------------------------------------------------------------- Test heart-rate scale

    @Test fun testScaleBandsAndColours() {
        assertEquals(TestHr.RED, TestHr.color(150.0))
        assertEquals(TestHr.RED, TestHr.color(164.9))
        assertEquals(TestHr.AMBER, TestHr.color(165.0))
        assertEquals(TestHr.AMBER, TestHr.color(171.9))
        assertEquals("172 is good", TestHr.GREEN, TestHr.color(172.0))
        assertEquals(TestHr.GREEN, TestHr.color(176.9))
        assertEquals(TestHr.PURPLE, TestHr.color(177.0))
        assertEquals(TestHr.PURPLE, TestHr.color(184.0))
        assertEquals(TestHr.PURPLE_GOLD, TestHr.color(185.0))
        assertEquals(TestHr.PURPLE_GOLD, TestHr.color(189.0))
        assertEquals(TestHr.GOLD, TestHr.color(190.0))
        assertEquals(TestHr.GOLD, TestHr.color(199.0))
        assertEquals(TestHr.RED_GOLD, TestHr.color(200.0))
        assertEquals(TestHr.RED_GOLD, TestHr.color(212.0))
        assertEquals(7, TestHr.COLORS.size)
        assertEquals("under 165", TestHr.rangeText(0)); assertEquals("172–177", TestHr.rangeText(2)); assertEquals("200+", TestHr.rangeText(6))
    }

    @Test fun testScaleSecondsAndSummary() {
        val hr = listOf<Double?>(160.0, 168.0, 172.0, 175.0, null, 180.0, 186.0, 195.0, 205.0, 150.0)
        val sec = TestHr.bandSeconds(hr, 0, hr.lastIndex)!!
        assertEquals(listOf(2.0, 1.0, 2.0, 1.0, 1.0, 1.0, 1.0), sec)
        // 6 of 9 samples at 172 or more
        assertEquals(6.0 / 9, TestHr.shareAtLine(sec)!!, 1e-9)
        assertEquals("67% at 172+", TestHr.summary(TestHr.shareAtLine(sec)!!))
        assertEquals("61% at 172+", TestHr.summary(0.61))
        // a slice only, and no samples
        assertEquals(listOf(0.0, 1.0, 1.0, 0.0, 0.0, 0.0, 0.0), TestHr.bandSeconds(hr, 1, 2))
        assertNull(TestHr.bandSeconds(listOf(null, null), 0, 1))
        assertNull(TestHr.shareAtLine(null))
    }

    @Test fun testStepsUseTheTestSchemeOnCurves() {
        assertEquals(TestHr.LINES, StepCurve.hrLines(StepCurve.HrScheme.TEST, 153.0))
        assertEquals(TestHr.GREEN, StepCurve.hrColor(174.0, StepCurve.HrScheme.TEST, 153.0))
        assertEquals(TestHr.RED, StepCurve.hrColor(160.0, StepCurve.HrScheme.TEST, 153.0))
        // the SubT scheme is unchanged
        assertEquals(StepCurve.C_GREEN, StepCurve.hrColor(170.0, StepCurve.HrScheme.SUBT, 153.0))
    }

    // ---------------------------------------------------------------- automatic Test

    @Test fun autoTestNames() {
        for (n in listOf("5K TT", "Time trial 3 km", "CP test", "CPT 9 min", "Club race")) assertTrue(n, TestHr.isAutoTestName(n, null))
        assertTrue("the planned workout's name counts too", TestHr.isAutoTestName("Morning Run", "5K TT"))
        for (n in listOf("6'x4 repeats", "Easy run", "Race pace 3x2k", "Long run")) assertFalse(n, TestHr.isAutoTestName(n, null))
        assertFalse(TestHr.isAutoTestName(null, ""))
    }

    /** Warm-up 600 s, a 1800 s effort (HR half at 170, half at 180), cool-down 600 s, planned the same. */
    private fun ttRaw(name: String): JSONObject {
        val segs = listOf(Triple(600, 200.0, 140.0), Triple(1800, 340.0, 0.0), Triple(600, 200.0, 140.0))
        val ivs = JSONArray(); val w = JSONArray(); val hr = JSONArray(); val time = JSONArray(); val cad = JSONArray()
        var t = 0
        for ((k, sg) in segs.withIndex()) {
            val start = t
            repeat(sg.first) { i ->
                w.put(sg.second); time.put(t)
                hr.put(if (sg.third > 0) sg.third else if (i < sg.first / 2) 170.0 else 180.0)
                // per-foot cadence: running 88 (176 spm); the first 60 s of the cool-down walking at 50 (100 spm)
                cad.put(if (k == 2 && i < 60) 50.0 else 88.0)
                t++
            }
            ivs.put(JSONObject().put("type", "WORK").put("start_index", start).put("end_index", t).put("moving_time", sg.first).put("elapsed_time", sg.first)
                .put("distance", sg.first * 3.5).put("average_watts", sg.second).put("average_cadence", 80.0))
        }
        fun pw(lo: Int, hi: Int, d: Int) = JSONObject().put("duration", d).put("power", JSONObject().put("start", lo).put("end", hi).put("units", "%ftp"))
        val doc = JSONObject().put("steps", JSONArray().put(pw(55, 70, 600).put("warmup", true)).put(pw(97, 102, 1800)).put(pw(55, 70, 600).put("cooldown", true)))
        fun st(ty: String, d: JSONArray) = JSONObject().put("type", ty).put("data", d)
        return JSONObject()
            .put("a", JSONObject().put("id", "x1").put("name", name).put("type", "Run").put("start_date_local", "2026-11-28T08:00:00")
                .put("moving_time", t).put("icu_ftp", 350.0).put("paired_event_id", 7))
            .put("i", JSONObject().put("icu_intervals", ivs))
            .put("s", JSONArray().put(st("time", time)).put(st("watts", w)).put(st("heartrate", hr)).put(st("cadence", cad)))
            .put("e", JSONObject().put("id", 7).put("name", name).put("workout_doc", doc))
    }

    @Test fun timeTrialWorkIsATestOnTheWorkoutPage() {
        val raw = ttRaw("5K TT")
        // other screens keep the plan as it is
        assertEquals(WorkoutDetail.Kind.WORK, WorkoutDetail.fromRaw(raw, null).steps[1].kind)
        val det = WorkoutDetail.fromRaw(raw, null, powerBars = true, autoTest = true)
        val tt = det.steps[1]
        assertEquals(WorkoutDetail.Kind.TEST, tt.kind); assertTrue(tt.autoTest); assertFalse(tt.marked)
        assertEquals(WorkoutDetail.Kind.WARMUP, det.steps[0].kind); assertEquals(WorkoutDetail.Kind.COOLDOWN, det.steps[2].kind)
        assertEquals(1, det.tests.size); assertNull("no SubT work summary", det.work)
        // the Test scale: half the effort at 180 (172+), half at 170
        assertEquals(0.5, tt.testShare!!, 1e-9)
        assertEquals(StepCurve.HrScheme.TEST, StepCurve.scheme(det, tt))
        // completed vs plan still counts it as the planned work
        assertEquals(1800, det.vsPlan!!.workSec)
        // a hand mark still wins
        val marked = WorkoutDetail.fromRaw(raw, null, powerBars = true, overrides = mapOf(2 to WorkoutDetail.Kind.WORK), autoTest = true)
        assertEquals(WorkoutDetail.Kind.WORK, marked.steps[1].kind); assertFalse(marked.steps[1].autoTest); assertTrue(marked.steps[1].marked)
        // not a time trial: work stays work
        val subt = WorkoutDetail.fromRaw(ttRaw("30' steady"), null, powerBars = true, autoTest = true)
        assertEquals(WorkoutDetail.Kind.WORK, subt.steps[1].kind); assertNull(subt.steps[1].hrTestSec)
    }

    // ---------------------------------------------------------------- running-only cadence

    @Test fun runningOnlyCadence() {
        val c = listOf<Double?>(88.0, 90.0, null, 50.0, 0.0, 86.0)
        // walking (50 → 100 spm) and stops (0) left out: (88 + 90 + 86) / 3
        assertEquals(88.0, StepCadence.perFoot(c, 0, c.lastIndex)!!, 1e-9)
        assertEquals(89.0, StepCadence.perFoot(c, 0, 1)!!, 1e-9)
        // exactly 140 spm counts, 139 doesn't
        assertEquals(70.0, StepCadence.perFoot(listOf(70.0, 69.5), 0, 1)!!, 1e-9)
        assertNull("only walking", StepCadence.perFoot(c, 3, 4))
        assertNull("no stream", StepCadence.perFoot(emptyList(), 0, 10))
        // fall back to the lap average
        assertEquals(80.0, StepCadence.forStep(emptyList(), 0, 10, 80.0)!!, 1e-9)
        assertEquals(80.0, StepCadence.forStep(c, 3, 4, 80.0)!!, 1e-9)
        assertNull(StepCadence.forStep(emptyList(), 0, 10, 0.0))
        // in the build: the cool-down's walking minute doesn't pull its cadence down; the lap average (80) is replaced
        val det = WorkoutDetail.fromRaw(ttRaw("Easy run"), null, powerBars = true)
        assertEquals(88.0, det.steps[2].cadence!!, 1e-9)
        assertEquals(88.0, det.steps[0].cadence!!, 1e-9)
        // without a cadence stream the lap average stays
        val raw = ttRaw("Easy run")
        val s = raw.getJSONArray("s"); val keep = JSONArray()
        for (i in 0 until s.length()) if (s.getJSONObject(i).optString("type") != "cadence") keep.put(s.getJSONObject(i))
        raw.put("s", keep)
        assertEquals(80.0, WorkoutDetail.fromRaw(raw, null, powerBars = true).steps[2].cadence!!, 1e-9)
    }

    // ---------------------------------------------------------------- merge with next lap

    private fun lapsOf(vararg ends: Int): JSONArray {
        val a = JSONArray(); var s = 0
        for ((i, e) in ends.withIndex()) {
            a.put(JSONObject().put("id", i + 1).put("type", if (i % 2 == 0) "RECOVERY" else "WORK").put("start_index", s).put("end_index", e)
                .put("average_watts", 200 + i).put("label", if (i == 1) "Rep 1" else JSONObject.NULL))
            s = e
        }
        return a
    }

    @Test fun mergeBodyJoinsTwoLaps() {
        val laps = lapsOf(600, 900, 920, 1040, 1340)
        val body = LapJoin.mergeBody(laps, 900)!!
        assertEquals(4, body.length())
        val m = body.getJSONObject(2)
        assertEquals(900, m.getInt("start_index")); assertEquals(1040, m.getInt("end_index")); assertEquals("RECOVERY", m.getString("type"))   // RECOVERY + WORK: the first lap's type
        assertFalse("no stale numbers on the joined lap", m.has("average_watts"))
        // the other laps go back as they came
        assertEquals(laps.getJSONObject(0).toString(), body.getJSONObject(0).toString())
        assertEquals(laps.getJSONObject(1).toString(), body.getJSONObject(1).toString())
        assertEquals(laps.getJSONObject(4).toString(), body.getJSONObject(3).toString())
        // the first lap's label is kept
        assertEquals("Rep 1", LapJoin.mergeBody(laps, 600)!!.getJSONObject(1).getString("label"))
        // the input isn't changed
        assertEquals(5, laps.length())
        // not on the last lap, nor on a start that isn't there
        assertNull(LapJoin.mergeBody(laps, 1040))
        assertNull(LapJoin.mergeBody(laps, 905))
        assertEquals(3, LapJoin.indexOfStart(laps, 920)); assertEquals(-1, LapJoin.indexOfStart(laps, 1))
        assertEquals(0, LapJoin.laps(null).length())
        assertEquals(5, LapJoin.laps(JSONObject().put("icu_intervals", laps)).length())
    }

    @Test fun mergedLapsAreUndoable() {
        val old = lapsOf(600, 900)
        val r = FixLog.Rec("r1", 1L, "2026-11-28", FixLog.Why.LAPS, FixLog.Kind.ACTIVITY_INTERVALS, "x1", "Run: laps 1 + 2",
            JSONObject().put("icu_intervals", old), JSONObject().put("icu_intervals", LapJoin.mergeBody(old, 0)), note = "joined laps 1 and 2")
        assertTrue(r.undoable)
        assertEquals("joined laps 1 and 2", FixLog.describe(r))
        // survives the change log's storage
        val back = FixLog.Rec.fromJson(r.toJson())
        assertEquals(FixLog.Kind.ACTIVITY_INTERVALS, back.kind); assertEquals(FixLog.Why.LAPS, back.why)
        assertEquals(2, back.before!!.getJSONArray("icu_intervals").length())
    }

    // ---------------------------------------------------------------- marks that follow their lap

    @Test fun marksFollowTheirLapAfterAMerge() {
        val k = WorkoutDetail.Kind.TEST
        // step 5 (starts at 1040) marked, then laps 2 and 3 joined: it is step 4 now
        val all = StepMarks.withSpot(emptyMap(), "x1", 5, 1040, k)
        assertEquals(mapOf(5 to k), StepMarks.resolve(all["x1"]!!, listOf(0, 600, 900, 920, 1040)))
        assertEquals(mapOf(4 to k), StepMarks.resolve(all["x1"]!!, listOf(0, 600, 900, 1040)))
        // its lap gone (joined into the one before): the mark goes too
        assertTrue(StepMarks.resolve(all["x1"]!!, listOf(0, 600, 900)).isEmpty())
        // older marks (step number only) keep their step; without the laps every mark keeps its step
        val old = mapOf(StepMarks.Spot(3) to WorkoutDetail.Kind.RECOVERY, StepMarks.Spot(5, 1040) to k)
        assertEquals(mapOf(3 to WorkoutDetail.Kind.RECOVERY, 4 to k), StepMarks.resolve(old, listOf(0, 600, 900, 1040)))
        assertEquals(mapOf(3 to WorkoutDetail.Kind.RECOVERY, 5 to k), StepMarks.resolve(old, null))
        // stored as "5@1040", read back the same; older "3" still reads; parse() gives step numbers
        val json = StepMarks.toJsonSpots(mapOf("x1" to old))
        assertEquals(mapOf("x1" to old), StepMarks.parseSpots(json))
        assertEquals(mapOf("x1" to mapOf(3 to WorkoutDetail.Kind.RECOVERY, 5 to k)), StepMarks.parse(json))
        assertEquals(StepMarks.Spot(5, 1040), StepMarks.Spot.of("5@1040")); assertEquals(StepMarks.Spot(3), StepMarks.Spot.of("3")); assertNull(StepMarks.Spot.of("x"))
        // marking the same lap again replaces the mark; clearing removes it
        val again = StepMarks.withSpot(all, "x1", 4, 1040, WorkoutDetail.Kind.WORK)
        assertEquals(mapOf(StepMarks.Spot(4, 1040) to WorkoutDetail.Kind.WORK), again["x1"])
        assertTrue(StepMarks.withSpot(again, "x1", 4, 1040, null).isEmpty())
    }

    @Test fun aMarkOnAShortExtraLapShows() {
        // the reported case: an unplanned 0:20 lap ("Step") marked Test shows as a Test step, also after it was saved and read back
        val raw = ttRaw("Morning run")
        val ivs = raw.getJSONObject("i").getJSONArray("icu_intervals")
        // split the cool-down: a 20 s extra lap first
        val cd = ivs.getJSONObject(2); val s0 = cd.getInt("start_index")
        val extra = JSONObject(cd.toString()).put("end_index", s0 + 20).put("moving_time", 20).put("elapsed_time", 20)
        cd.put("start_index", s0 + 20).put("moving_time", 580).put("elapsed_time", 580)
        val list = JSONArray().put(ivs.getJSONObject(0)).put(ivs.getJSONObject(1)).put(extra).put(cd)
        raw.getJSONObject("i").put("icu_intervals", list)
        val before = WorkoutDetail.fromRaw(raw, null, powerBars = true, overrides = StepMarks.forRaw(ctx, raw), autoTest = true)
        assertEquals(4, before.steps.size)
        val st = before.steps[2]
        assertEquals(20, st.seconds)
        StepMarks.set(ctx, "x1", st.index, WorkoutDetail.Kind.TEST, st.start)
        val after = WorkoutDetail.fromRaw(raw, null, powerBars = true, overrides = StepMarks.forRaw(ctx, raw), autoTest = true)
        assertEquals(WorkoutDetail.Kind.TEST, after.steps[2].kind); assertTrue(after.steps[2].marked)
        assertNotNull(after.steps[2].hrTestSec)
        StepMarks.set(ctx, "x1", st.index, null, st.start)
        assertTrue(StepMarks.forRaw(ctx, raw).isEmpty())
    }

    // ---------------------------------------------------------------- one-line cards

    @Test fun oneLineCardText() {
        assertEquals("Load 80 (yours) · HR 77 · Power 85", CardLines.loadLine(LoadPick.Loads(77, 85, 73, 80)))
        assertEquals("Load 77 (HR) · HR 77 · Power 85", CardLines.loadLine(LoadPick.Loads(77, 85, 73, 77)))
        assertEquals("Load – · HR 77", CardLines.loadLine(LoadPick.Loads(77, null, null, null)))
        assertTrue(CardLines.loadAnswered(LoadPick.Loads(77, 85, 73, 80), savedHere = false))
        assertFalse(CardLines.loadAnswered(LoadPick.Loads(77, 85, 73, 77), savedHere = false))
        assertTrue("kept the HR load from the card", CardLines.loadAnswered(LoadPick.Loads(77, 85, 73, 77), savedHere = true))
        assertEquals("Sunday +20 (140 min)", CardLines.boostLine("Sunday", 20, 140))
        assertEquals("Sunday +20", CardLines.boostLine("Sunday", 20, null))
        assertEquals(140, CardLines.totalFromResult("Sunday is now 140 min (60' + 60')\nload 12"))
        assertNull(CardLines.totalFromResult(null))
        // answered cards are remembered per run
        assertFalse(CardLines.answered(ctx, CardLines.RUN_LOG, "x9"))
        CardLines.setAnswered(ctx, CardLines.RUN_LOG, "x9")
        assertTrue(CardLines.answered(ctx, CardLines.RUN_LOG, "x9")); assertFalse(CardLines.answered(ctx, CardLines.LOAD, "x9"))
        CardLines.setAnswered(ctx, CardLines.RUN_LOG, "x9", false)
        assertFalse(CardLines.answered(ctx, CardLines.RUN_LOG, "x9"))
    }
}
