package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Step roles (work / recovery) come from reading the planned steps, never from the Easy band or what was run. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RolesTest {
    private val K = WorkoutDetail.Kind.entries.associateBy { it.name }
    private fun hr(sec: Int, lo: Double, hi: Double) = JSONObject().put("duration", sec).put("hr", JSONObject().put("start", lo).put("end", hi).put("units", "%hr"))
    private fun pw(sec: Int, lo: Double, hi: Double) = JSONObject().put("duration", sec).put("power", JSONObject().put("start", lo).put("end", hi).put("units", "%ftp"))
    private fun grp(n: Int, vararg st: JSONObject) = JSONObject().put("reps", n).put("steps", JSONArray().apply { st.forEach { put(it) } })
    private fun doc(vararg st: JSONObject) = JSONObject().put("steps", JSONArray().apply { st.forEach { put(it) } })

    private val BUILDERS_HR = "Warmup\n- 15m 44-60% HR press lap\n\n10x\n- 5m 55-65% HR 58-72% (Med Int 91-94%SSp)\n- 30s 31-60% HR\n\nCooldown\n- 15m 44-64% HR press lap"
    private val BUILDERS_PW = "Warmup\n- 15m 44-62%\n\n10x\n- 5m 61-72% (Med Int 91-94%SSp)\n- 30s 31-40%\n\nCooldown\n- 15m 44-64% press lap"

    private fun buildersSegs(): List<Fixture.Seg> =
        listOf(Fixture.Seg(900, 200.0, 110.0)) + (0 until 10).flatMap { listOf(Fixture.Seg(300, 235.0, 132.0), Fixture.Seg(30, 150.0, 118.0)) } + Fixture.Seg(900, 200.0, 112.0)

    private fun check(det: WorkoutDetail.Detail) {
        assertEquals(10, det.steps.count { it.isWork })
        assertEquals(10, det.steps.count { it.kind == WorkoutDetail.Kind.RECOVERY })
        assertEquals(WorkoutDetail.Kind.WARMUP, det.steps.first().kind); assertEquals(WorkoutDetail.Kind.COOLDOWN, det.steps.last().kind)
        assertTrue(det.steps.filter { it.isWork }.all { it.seconds in 299..301 })
        val v = det.vsPlan!!
        assertEquals(10, v.repsPlanned); assertEquals(10, v.repsDone); assertEquals(300, v.repSec); assertEquals(3000, v.plannedWorkSec)
        assertEquals(10, det.work!!.count)
    }

    @Test fun buildersWithHeartRateTargetsCountTenWorkAndTenRecovery() {
        val d = doc(hr(900, 44.0, 60.0).put("warmup", true), grp(10, hr(300, 55.0, 65.0), hr(30, 31.0, 60.0)), hr(900, 44.0, 64.0).put("cooldown", true))
        check(WorkoutDetail.fromRaw(Fixture.hrRunRaw("b1", "60m 125bpm builders", BUILDERS_HR, d, buildersSegs()), null, powerBars = true))
    }

    @Test fun buildersWithPowerTargetsCountTenWorkAndTenRecovery() {
        val d = doc(pw(900, 44.0, 62.0).put("warmup", true), grp(10, pw(300, 61.0, 72.0), pw(30, 31.0, 40.0)), pw(900, 44.0, 64.0).put("cooldown", true))
        check(WorkoutDetail.fromRaw(Fixture.hrRunRaw("b2", "60m 125bpm builders", BUILDERS_PW, d, buildersSegs()), null, powerBars = true))
    }

    @Test fun anExplicitLabelDecidesBeforeTheTargets() {
        // the rest step is written with the higher target, but its own label says recovery
        val d = doc(hr(600, 50.0, 60.0).put("warmup", true), grp(3, hr(300, 60.0, 70.0), hr(60, 70.0, 80.0)), hr(600, 50.0, 60.0).put("cooldown", true))
        val desc = "Warmup\n- 10m 50-60% HR\n\n3x\n- 5m 60-70% HR rep\n- 1m 70-80% HR recovery\n\nCooldown\n- 10m 50-60% HR"
        val raw = Fixture.hrRunRaw("b3", "Reps", desc, d, listOf(Fixture.Seg(600, 200.0, 110.0)) + (0 until 3).flatMap { listOf(Fixture.Seg(300, 230.0, 130.0), Fixture.Seg(60, 160.0, 120.0)) } + Fixture.Seg(600, 200.0, 110.0))
        val det = WorkoutDetail.fromRaw(raw, null, powerBars = true)
        assertEquals(3, det.steps.count { it.isWork }); assertEquals(3, det.steps.count { it.kind == WorkoutDetail.Kind.RECOVERY })
    }

    @Test fun easyHalvesAndESteadyBlocksAreAllWork() {
        val ob = WorkoutDetail.fromRaw(Fixture.outBackRaw(), null, powerBars = true)
        assertEquals(2, ob.steps.count { it.isWork }); assertEquals(0, ob.steps.count { it.kind == WorkoutDetail.Kind.RECOVERY })
        val es = WorkoutDetail.fromRaw(Fixture.eSteadyRaw(), null, powerBars = true)
        assertEquals(listOf("WARMUP", "WORK", "WORK", "COOLDOWN"), es.steps.map { it.kind.name })
    }

    @Test fun progressionAndAlternatingMilesAreAllWork() {
        val prog = doc(hr(600, 50.0, 60.0).put("warmup", true), hr(900, 60.0, 65.0), hr(900, 55.0, 62.0), hr(900, 66.0, 72.0), hr(600, 50.0, 60.0).put("cooldown", true))
        val segs = listOf(Fixture.Seg(600, 200.0, 110.0), Fixture.Seg(900, 225.0, 125.0), Fixture.Seg(900, 215.0, 122.0), Fixture.Seg(900, 245.0, 135.0), Fixture.Seg(600, 200.0, 110.0))
        val p = WorkoutDetail.fromRaw(Fixture.hrRunRaw("p1", "Progression run", null, prog, segs), null, powerBars = true)
        assertEquals(3, p.steps.count { it.isWork }); assertEquals(0, p.steps.count { it.kind == WorkoutDetail.Kind.RECOVERY })
        // alternating miles: a repeat of a faster and a slower mile, both work
        val alt = doc(hr(600, 50.0, 60.0).put("warmup", true), grp(3, hr(480, 70.0, 75.0), hr(480, 60.0, 65.0)), hr(600, 50.0, 60.0).put("cooldown", true))
        val altSegs = listOf(Fixture.Seg(600, 200.0, 110.0)) + (0 until 3).flatMap { listOf(Fixture.Seg(480, 250.0, 140.0), Fixture.Seg(480, 225.0, 125.0)) } + Fixture.Seg(600, 200.0, 110.0)
        val a = WorkoutDetail.fromRaw(Fixture.hrRunRaw("a1", "Alternating miles", null, alt, altSegs), null, powerBars = true)
        assertEquals(6, a.steps.count { it.isWork }); assertEquals(0, a.steps.count { it.kind == WorkoutDetail.Kind.RECOVERY })
    }

    @Test fun aPlanWithNoRepeatBlockIsAllWorkBetweenWarmupAndCooldown() {
        val d = doc(hr(600, 50.0, 60.0).put("warmup", true), hr(1200, 70.0, 75.0), hr(300, 55.0, 60.0), hr(1200, 70.0, 75.0), hr(600, 50.0, 60.0).put("cooldown", true))
        val segs = listOf(Fixture.Seg(600, 200.0, 110.0), Fixture.Seg(1200, 250.0, 140.0), Fixture.Seg(300, 210.0, 120.0), Fixture.Seg(1200, 250.0, 140.0), Fixture.Seg(600, 200.0, 110.0))
        val det = WorkoutDetail.fromRaw(Fixture.hrRunRaw("n1", "Tempo blocks", null, d, segs), null, powerBars = true)
        assertEquals(3, det.steps.count { it.isWork })
    }

    @Test fun subtRepsAndExistingFixturesKeepTheirRoles() {
        val subt = WorkoutDetail.fromRaw(Fixture.workoutRaw(), null, powerBars = true)
        assertEquals(4, subt.steps.count { it.isWork }); assertEquals(3, subt.steps.count { it.kind == WorkoutDetail.Kind.RECOVERY })
        for (raw in listOf(Fixture.workoutRaw(), Fixture.outBackRaw(), Fixture.eSteadyRaw(), Fixture.outBackRaw(description = null))) {
            val a = WorkoutDetail.fromRaw(raw, null, powerBars = true).steps.map { it.kind }
            val b = WorkoutDetail.fromRaw(raw, null).steps.map { it.kind }
            assertEquals(b, a)
        }
    }

    @Test fun loadAndWalkingBarsHaveTheirData() {
        val det = WorkoutDetail.fromRaw(Fixture.workoutRaw(), null)
        assertEquals(WorkoutDetail.STOP_BINS, det.stopBins.size)
        val v = WorkoutDetail.VsPlan(3000, 3300, 1000, 1000, 0, 0, 1, 1, 29, 31, 0)
        assertTrue(v.footnote().contains("load 29 of 31 planned")); assertEquals("All steps done", v.footnote(withLoad = false))
    }
}
