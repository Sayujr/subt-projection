package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkoutTextTest {
    @Test fun readsStepsRepeatsAndTargets() {
        val r = WorkoutText.parse("Warmup\n- 15m 60-70%\n\nMain set 6x\n- 6m 91-94%\n- 2m 55%\n\nCooldown\n- 10m Z1 HR")
        assertEquals(4, r.steps.size)
        assertEquals(6, r.steps[1].reps)
        assertEquals(15 * 60 + 6 * 8 * 60 + 10 * 60, r.seconds)
        assertEquals(WorkoutText.Unit.ZONE_HR, r.steps[3].unit)
        assertTrue(r.issues.isEmpty())
        assertEquals("91–94% (273–282 W)", WorkoutText.target(r.steps[1], 300.0))
    }

    @Test fun distancesAndFlags() {
        val r = WorkoutText.parse("- 2km 75% LTHR\n- easy jog\n- 1h30 65%")
        assertEquals(2000.0, r.steps[0].meters, 0.1)
        assertEquals(WorkoutText.Unit.PCT_LTHR, r.steps[0].unit)
        assertEquals(2, r.issues.count { it.line == 2 })
        assertEquals(5400, r.steps[2].seconds)
    }
}
