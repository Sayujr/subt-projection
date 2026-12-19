package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Wattson's step engine: timed progress, pause rules, auto-jumps, manual fixes, in-band (pure; no Android). */
class WattsonEngineTest {
    private fun step(i: Int, k: WStepKind, s: Int, lo: Double?, hi: Double?) = WStep(i, k, s, null, lo, hi)

    /** Warm-up 15 min, 4 x (5 min work 250-270 W, 2 min rest <= 180 W), cool-down 10 min. */
    private fun plan(warm: Int = 900, work: Int = 300, rest: Int = 120, restHi: Double? = 180.0): WPlan {
        val st = ArrayList<WStep>()
        st += step(0, WStepKind.WARMUP, warm, 150.0, 200.0)
        repeat(4) { st += step(st.size, WStepKind.WORK, work, 250.0, 270.0); st += step(st.size, WStepKind.REST, rest, restHi?.let { 100.0 }, restHi) }
        st.removeAt(st.lastIndex)
        st += step(st.size, WStepKind.COOLDOWN, 600, 150.0, 200.0)
        return WPlan(1L, "Test", "2026-01-01", WRunType.SUBT, st, 300.0)
    }

    private class Run(val e: WattsonEngine) {
        val events = ArrayList<WEvent>()
        var t = 0
        fun feed(secs: Int, w: Double?, cad: Double? = if ((w ?: 0.0) > 0) 170.0 else 0.0) {
            repeat(secs) { events += e.tick(WSample(t * 1000L, t, w, cad, 3.0, 1.0, t * 3.0, 150)); t++ }
        }
        fun jumps() = events.filterIsInstance<WEvent.Jumped>().map { it.jump }
    }

    @Test fun timedProgressAndNotices() {
        val r = Run(WattsonEngine(plan()))
        r.feed(900, 170.0)
        assertEquals(1, r.e.step); assertEquals(0, r.e.stepElapsed)
        assertTrue(r.events.contains(WEvent.StepStart(0)))
        assertTrue(r.events.contains(WEvent.NextSoon(1, 30)))
        assertTrue(r.events.contains(WEvent.StepEnd(0)))
        assertTrue(r.events.contains(WEvent.StepStart(1)))
        r.feed(150, 260.0)
        assertTrue(r.events.contains(WEvent.Halfway(1)))
        r.feed(120, 260.0)
        assertTrue(r.events.contains(WEvent.SecsLeft(1, 30)))
        r.feed(30, 260.0)
        assertEquals(2, r.e.step)
        assertTrue(r.jumps().isEmpty())
    }

    @Test fun warmupPausesWhenStandingAndResumes() {
        val r = Run(WattsonEngine(plan()))
        r.feed(100, 170.0)
        r.feed(10, 0.0, 0.0)
        assertTrue(r.e.paused)
        assertEquals(100, r.e.stepElapsed)   // the seconds standing before the pause are taken back
        assertTrue(r.events.contains(WEvent.Paused))
        r.feed(1, 170.0)
        assertTrue(r.e.paused)
        r.feed(1, 170.0)
        assertFalse(r.e.paused)
        assertTrue(r.events.contains(WEvent.Resumed))
    }

    @Test fun missingSensorDataDoesNotPause() {
        val r = Run(WattsonEngine(plan()))
        r.feed(100, 170.0)
        r.feed(10, null, null)
        assertFalse(r.e.paused)
    }

    @Test fun restAndWorkNeverPause() {
        val r = Run(WattsonEngine(plan()))
        r.feed(900, 170.0); r.feed(300, 260.0)
        assertEquals(2, r.e.step)
        r.feed(30, 0.0, 0.0)
        assertFalse(r.e.paused); assertEquals(30, r.e.stepElapsed)
        r.feed(90, 0.0, 0.0)
        assertEquals(3, r.e.step)
        r.feed(10, 0.0, 0.0)
        assertFalse(r.e.paused)
    }

    @Test fun warmupEndsEarlyBackdatedToTheRise() {
        val r = Run(WattsonEngine(plan()))
        r.feed(700, 170.0)
        r.feed(40, 260.0)
        val j = r.jumps().single()
        assertEquals(0, j.fromStep); assertEquals(1, j.toStep); assertTrue(j.auto)
        assertEquals(1, r.e.step)
        // rise at second 700; 40 s later the rep is 40 s old
        assertEquals(40, r.e.stepElapsed)
    }

    @Test fun shortSpikeInWarmupIsIgnored() {
        val r = Run(WattsonEngine(plan()))
        r.feed(700, 170.0); r.feed(25, 320.0); r.feed(60, 170.0)
        assertTrue(r.jumps().isEmpty()); assertEquals(0, r.e.step)
    }

    @Test fun earlyWarmupNeedsSixtySeconds() {
        val r = Run(WattsonEngine(plan()))
        r.feed(200, 170.0); r.feed(50, 260.0)
        assertTrue(r.jumps().isEmpty())
        r.feed(25, 260.0)
        assertEquals(1, r.jumps().size); assertEquals(1, r.e.step)
    }

    @Test fun snapBackWhenPowerFallsBackInRepOne() {
        val r = Run(WattsonEngine(plan()))
        r.feed(700, 170.0); r.feed(40, 260.0)
        assertEquals(1, r.e.step)
        r.feed(20, 170.0)
        assertEquals(0, r.e.step)
        val last = r.jumps().last()
        assertEquals("snap back", last.reason)
        // as if it never left: warm-up time kept running
        assertTrue(r.e.stepElapsed in 755..760)
    }

    @Test fun firstMinuteIsBlocked() {
        val p = WPlan(null, "R", "2026-01-01", WRunType.SUBT, listOf(step(0, WStepKind.REST, 300, null, 150.0), step(1, WStepKind.WORK, 300, 250.0, 270.0)), null)
        val r = Run(WattsonEngine(p))
        r.feed(60, 260.0)
        assertTrue(r.jumps().isEmpty())
        r.feed(1, 260.0)
        assertEquals(1, r.e.step)
    }

    @Test fun restToRepWhenStartedEarly() {
        val r = Run(WattsonEngine(plan()))
        r.feed(900, 170.0); r.feed(300, 260.0)
        assertEquals(2, r.e.step)
        r.feed(30, 100.0); r.feed(30, 260.0)
        val j = r.jumps().single()
        assertEquals(3, j.toStep); assertEquals("rep started", j.reason)
        assertEquals(30, r.e.stepElapsed)
    }

    @Test fun repToRestWhenStoppedEarly() {
        val r = Run(WattsonEngine(plan()))
        r.feed(900, 170.0); r.feed(200, 260.0); r.feed(40, 100.0)
        val j = r.jumps().single()
        assertEquals(1, j.fromStep); assertEquals(2, j.toStep)
        assertEquals(40, r.e.stepElapsed)
    }

    @Test fun repToRestWithoutRestTargetUsesThreeQuartersOfWork() {
        val r = Run(WattsonEngine(plan(restHi = null)))
        r.feed(900, 170.0); r.feed(200, 260.0); r.feed(40, 195.0)   // 195 W > 75 % of 250
        assertTrue(r.jumps().isEmpty())
        r.feed(40, 150.0)
        assertEquals(2, r.e.step)
    }

    @Test fun countedEffortsJumpAFarBehindEngineToTheMatchingRep() {
        // long rests: the engine sits in rest 1 while two efforts happen during the block after a manual fix
        val r = Run(WattsonEngine(plan(warm = 600, work = 60, rest = 600, restHi = 150.0)))
        r.feed(600, 170.0); r.feed(60, 260.0); r.feed(40, 100.0)
        assertEquals(2, r.e.step)
        r.events += r.e.jump(2)
        r.feed(30, 260.0); r.feed(30, 100.0); r.feed(40, 260.0)
        val j = r.jumps().last()
        assertTrue(j.auto)
        assertEquals(5, j.toStep)   // rep 3, not rep 2
    }

    @Test fun manualFixBlocksAutoJumpsForAMinute() {
        val r = Run(WattsonEngine(plan()))
        r.feed(900, 170.0); r.feed(300, 260.0)
        r.events += r.e.jump(2)
        r.feed(40, 260.0)
        assertEquals(1, r.jumps().size)  // only the manual one
        assertEquals(2, r.e.step)
    }

    @Test fun coolDownEffortIsExtraWork() {
        val r = Run(WattsonEngine(plan()))
        r.feed(900, 170.0)
        r.events += r.e.jump(8)
        r.feed(70, 170.0)
        r.feed(70, 260.0)
        assertTrue(r.events.any { it is WEvent.ExtraWork })
        assertTrue(r.e.extraActive)
        assertEquals(0, r.e.inBand())
        r.feed(45, 120.0)
        assertFalse(r.e.extraActive)
        val x = r.e.extras.single()
        assertNotNull(x.second)
        assertTrue(x.second!! - x.first in 68..72)
    }

    @Test fun manualJumpMatchesTheWatchAndUndoPutsItBack() {
        val r = Run(WattsonEngine(plan()))
        r.feed(100, 170.0)
        r.e.jump(3, leftSec = 100)
        assertEquals(3, r.e.step); assertEquals(200, r.e.stepElapsed); assertEquals(100, r.e.stepLeft)
        r.feed(10, 260.0)
        val ev = r.e.undoJump()
        assertEquals(0, r.e.step); assertEquals(110, r.e.stepElapsed)
        assertEquals("undo", (ev.single() as WEvent.Jumped).jump.reason)
        assertTrue(r.e.undoJump().isEmpty())
    }

    @Test fun nudgeKeepsTheTimeInTheStep() {
        val r = Run(WattsonEngine(plan()))
        r.feed(900, 170.0); r.feed(50, 260.0)
        r.e.nudge(+1)
        assertEquals(2, r.e.step); assertEquals(50, r.e.stepElapsed)
        r.e.nudge(-1)
        assertEquals(1, r.e.step); assertEquals(50, r.e.stepElapsed)
        assertEquals("confirmed", (r.e.confirm().single() as WEvent.Jumped).jump.reason)
    }

    @Test fun inBandSkipsTheRampOnLongWorkStepsAndUsesTheAverage() {
        val r = Run(WattsonEngine(plan()))
        r.feed(899, 170.0)
        assertEquals(0, r.e.inBand())   // warm-up 150-200
        r.feed(1, 170.0)
        r.feed(3, 260.0)
        assertNull(r.e.inBand())        // first 5 s of a 300 s work step
        r.feed(10, 260.0)
        assertEquals(0, r.e.inBand())
        r.feed(1, 300.0)                // one high second: the 10 s average (264 W) is still in band
        assertEquals(0, r.e.inBand())
        r.feed(10, 400.0)
        assertEquals(1, r.e.inBand())
    }

    @Test fun shortWorkStepsAreJudgedRaw() {
        val p = WPlan(null, "R", "2026-01-01", WRunType.SUBT, listOf(step(0, WStepKind.WORK, 45, 250.0, 270.0), step(1, WStepKind.REST, 15, null, null)), null)
        val r = Run(WattsonEngine(p))
        r.feed(1, 260.0)
        assertEquals(0, r.e.inBand())
        r.feed(1, 300.0)
        assertEquals(1, r.e.inBand())
    }

    @Test fun lastStepEndsTheRunOnce() {
        val p = WPlan(null, "R", "2026-01-01", WRunType.EASY, listOf(step(0, WStepKind.WORK, 30, null, null)), null)
        val r = Run(WattsonEngine(p))
        r.feed(40, 200.0)
        assertEquals(1, r.events.count { it == WEvent.RunEnd })
        assertEquals(0, r.e.step); assertEquals(0, r.e.stepLeft)
    }

    @Test fun restoreAddsTheLostTime() {
        val r = Run(WattsonEngine(plan()))
        r.feed(100, 170.0)
        val p = r.e.persist()
        val e2 = WattsonEngine(plan())
        e2.restore(p, 30)
        assertEquals(0, e2.step); assertEquals(130, e2.stepElapsed); assertEquals(130, e2.total)
    }
}
