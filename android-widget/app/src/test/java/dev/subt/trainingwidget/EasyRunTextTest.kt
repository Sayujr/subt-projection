package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Test

/** Easy runs the app adds: 2 equal steps of half the time, in the plan's step format (made-up ranges). */
class EasyRunTextTest {
    @Test fun halvesAndStepTimes() {
        assertEquals(1800 to 1800, EasyRunText.halves(60))
        assertEquals(1050 to 1050, EasyRunText.halves(35))
        assertEquals("30m", EasyRunText.stepTime(1800))
        assertEquals("17m30s", EasyRunText.stepTime(1050))
    }

    @Test fun hrModeIsThePlansFormat() {
        assertEquals("- 30m 59-64.5% HR (61-65%FMP)\n- 30m 59-64.5% HR (61-65%FMP)\n\nAdded by Training Today",
            EasyRunText.build(60, "61-65%", "Added by Training Today", "59-64.5", RunTargets.Mode.HR))
    }

    @Test fun powerModeKeepsHrAsNote() {
        assertEquals("- 20m 61-65% (59-64.5%HRn)\n- 20m 61-65% (59-64.5%HRn)\n\nn",
            EasyRunText.build(40, "61-65%", "n", "59-64.5", RunTargets.Mode.POWER))
    }

    @Test fun powerOnlyWithoutAnHrRange() {
        assertEquals("- 22m30s 62-66%\n- 22m30s 62-66%\n\nn", EasyRunText.build(45, "62-66%", "n"))
    }

    @Test fun noWarmupOrCooldownAndTotalTimeKept() {
        val text = EasyRunText.build(45, "61-65%", "note", "59-64.5")
        assertEquals(false, text.contains("Warmup") || text.contains("Cooldown"))
        assertEquals(listOf(1350, 1350), PowerBars.parseDescription(text).map { it.seconds })
    }

    @Test fun readByRunTargetsAsTheSameSteps() {
        // the HR form converts to the power form and back without changing step lengths
        val hr = EasyRunText.build(50, "61-65%", "n", "59-64.5", RunTargets.Mode.HR)
        val pw = EasyRunText.build(50, "61-65%", "n", "59-64.5", RunTargets.Mode.POWER)
        assertEquals(RunTargets.Mode.HR, RunTargets.modeOf(hr))
        assertEquals(RunTargets.Mode.POWER, RunTargets.modeOf(pw))
        assertEquals(pw, RunTargets.convert("Easy run", hr, RunTargets.Mode.POWER))
    }
}
