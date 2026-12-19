package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cadence in steps per minute: colours, averages and the trend points per run type (pure; example numbers only). */
class CadenceTest {
    private fun seg(role: Cadence.Role, sec: Int, spm: Double?, m: Double = 0.0, fmp: Boolean = false) = Cadence.Seg(role, sec, spm, m, fmp)

    @Test fun stepsPerMinuteIsPerFootTimesTwo() {
        assertEquals(180, Cadence.spm(90.0))
        assertEquals(171, Cadence.spm(85.4))
        assertNull(Cadence.spm(0.0))
        assertNull(Cadence.spm(null))
    }

    @Test fun coloursFollowTheCutOffs() {
        assertEquals(Cadence.Level.GOOD, Cadence.level(174))
        assertEquals(Cadence.Level.GOOD, Cadence.level(185))
        assertEquals(Cadence.Level.WARN, Cadence.level(173))
        assertEquals(Cadence.Level.WARN, Cadence.level(166))
        assertEquals(Cadence.Level.BAD, Cadence.level(165))
        assertEquals(GymColors.GOOD, Cadence.color(176))
        assertEquals(GymColors.WARN, Cadence.color(170))
        assertEquals(GymColors.BAD, Cadence.color(160))
    }

    @Test fun averageIsTimeWeightedAndLeavesOutWalking() {
        val segs = listOf(seg(Cadence.Role.WORK, 600, 180.0), seg(Cadence.Role.WORK, 300, 171.0), seg(Cadence.Role.RECOVERY, 120, 110.0), seg(Cadence.Role.WORK, 60, null))
        assertEquals(177.0, Cadence.average(segs)!!, 1e-9)
        assertEquals(171.0 to 180.0, Cadence.range(segs))
        assertNull(Cadence.average(listOf(seg(Cadence.Role.OTHER, 300, 100.0))))
    }

    @Test fun paceIsMinutesPerMile() {
        // 1609.344 m in 480 s: 8:00 /mi
        assertEquals(8.0, Cadence.paceMinMi(listOf(seg(Cadence.Role.OTHER, 480, 170.0, 1609.344)))!!, 1e-9)
        assertEquals("8:00", Cadence.paceText(8.0))
        assertEquals("7:30", Cadence.paceText(7.5))
        assertEquals("8:00", Cadence.paceText(7.9999))
    }

    @Test fun subtUsesWorkStepsOnly() {
        val segs = listOf(seg(Cadence.Role.WARMUP, 900, 166.0), seg(Cadence.Role.WORK, 600, 182.0), seg(Cadence.Role.RECOVERY, 60, 150.0),
            seg(Cadence.Role.WORK, 600, 180.0), seg(Cadence.Role.COOLDOWN, 600, 167.0))
        val p = Cadence.points("SubT 6'x5", "2026-03-03", 3600, segs)
        assertEquals(setOf(Cadence.Type.SUBT), p.keys)
        assertEquals(181.0, p.getValue(Cadence.Type.SUBT).spm, 1e-9)
        assertEquals(1200, p.getValue(Cadence.Type.SUBT).seconds)
    }

    @Test fun longLeavesOutWarmUpCoolDownAndRecoveries() {
        val segs = listOf(seg(Cadence.Role.WARMUP, 600, 160.0), seg(Cadence.Role.WORK, 5400, 172.0), seg(Cadence.Role.RECOVERY, 120, 120.0), seg(Cadence.Role.COOLDOWN, 600, 160.0))
        val p = Cadence.points("Long run", "2026-03-04", 6720, segs)
        assertEquals(172.0, p.getValue(Cadence.Type.LONG).spm, 1e-9)
        assertFalse(Cadence.Type.EASY in p)
    }

    @Test fun easyIsTheWholeRunAndFmpStepsAlsoMakeAFatMaxPoint() {
        val segs = listOf(seg(Cadence.Role.WARMUP, 600, 164.0, fmp = true), seg(Cadence.Role.WORK, 1800, 170.0, fmp = true), seg(Cadence.Role.COOLDOWN, 600, 166.0, fmp = true))
        val p = Cadence.points("Easy", "2026-03-03", 3000, segs)
        assertEquals((600 * 164.0 + 1800 * 170.0 + 600 * 166.0) / 3000, p.getValue(Cadence.Type.EASY).spm, 1e-9)
        // FatMax: the %FMP steps, not warm-up / cool-down
        assertEquals(170.0, p.getValue(Cadence.Type.FATMAX).spm, 1e-9)
    }

    @Test fun timeTrialsAndRacesAreLeftOut() {
        val segs = listOf(seg(Cadence.Role.WORK, 1200, 186.0))
        assertTrue(Cadence.points("5K TT", "2026-03-07", 1200, segs).isEmpty())
        assertTrue(Cadence.points("Morning run", "2026-03-07", 1200, segs, race = true).isEmpty())
    }
}
