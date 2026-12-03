package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Easy and E-Steady runs: HR mode and Power mode as text, converting exactly both ways (pure). */
class RunTargetsTest {
    private val outBack = "2x\n- 30m 59-64.5% HR (61-65%FMP) press lap"
    private val eSteady = "Warmup\n- 10m 59-64% HR (61-65%FMP) press lap\n\n- 60m 60-70% HR (64-67%FMP) press lap\n- 60m 67-73% HR (67-70%FMP) press lap\n\nCooldown\n- 10m 59-66% HR (61-65%FMP) press lap"
    private val H = RunTargets.Mode.HR
    private val P = RunTargets.Mode.POWER

    @Test fun powerModeWritesPowerAsTargetAndHrAsANote() {
        assertEquals("2x\n- 30m 61-65% (59-64.5%HRn) press lap", RunTargets.convert("60m Easy", outBack, P))
        assertEquals("Warmup\n- 10m 61-65% (59-64%HRn) press lap\n\n- 60m 64-67% (60-70%HRn) press lap\n- 60m 67-70% (67-73%HRn) press lap\n\nCooldown\n- 10m 61-65% (59-66%HRn) press lap",
            RunTargets.convert("120m E-Steady", eSteady, P))
    }

    @Test fun roundTripHrToPowerToHrIsExact() {
        for ((name, d) in listOf("60m Easy" to outBack, "120m E-Steady" to eSteady, "Easy 45" to "- 45m 59-64.5% HR (61-65%FMP) Keep HR under 130 bpm")) {
            val power = RunTargets.convert(name, d, P)
            assertFalse(power == d)
            assertEquals(d, RunTargets.convert(name, power, H))
            // and the other way round
            assertEquals(power, RunTargets.convert(name, RunTargets.convert(name, power, H), P))
        }
    }

    @Test fun lengthsNeverChange() {
        for ((name, d) in listOf("60m Easy" to outBack, "120m E-Steady" to eSteady)) for (m in listOf(H, P)) {
            val out = RunTargets.convert(name, d, m)
            assertTrue(PowerBars.sameStepLengths(d, out))
            assertEquals(d.lines().size, out.lines().size)
        }
        assertEquals(listOf(1800, 1800), PowerBars.parseDescription(RunTargets.convert("Easy", outBack, P)).map { it.seconds })
        // the HR note of Power mode is not read as a power note
        assertTrue(PowerBars.parseDescription(RunTargets.convert("Easy", outBack, P)).all { it.note == null })
    }

    @Test fun onlyEasyAndESteadyAreTouched() {
        assertTrue(RunTargets.eligible("60m Easy", outBack)); assertTrue(RunTargets.eligible("120m E-Steady", eSteady)); assertTrue(RunTargets.eligible("Easy run", outBack))
        assertFalse(RunTargets.eligible("Long run 26 km", outBack)); assertFalse(RunTargets.eligible("3x10' SubT", outBack)); assertFalse(RunTargets.eligible("5K TT", outBack))
        assertFalse("app-created double", RunTargets.eligible("Easy run (double)", outBack))
        assertFalse(RunTargets.eligible("Easy run", "- 35m 61-65%\n\nAdded by Training Today (easy run)"))
        assertNull(RunTargets.rewritten("Long run 26 km", outBack, P))
        assertNull(RunTargets.rewritten("60m Easy", null, P)); assertNull(RunTargets.rewritten("60m Easy", "  ", P))
    }

    @Test fun alreadyConvertedRunsAreLeftUnchanged() {
        assertNull(RunTargets.rewritten("60m Easy", outBack, H)); assertNull(RunTargets.rewritten("120m E-Steady", eSteady, H))
        val p = RunTargets.convert("60m Easy", outBack, P)
        assertNull(RunTargets.rewritten("60m Easy", p, P))
        assertEquals(p, RunTargets.rewritten("60m Easy", outBack, P))
        assertEquals(RunTargets.Mode.HR, RunTargets.modeOf(outBack)); assertEquals(RunTargets.Mode.POWER, RunTargets.modeOf(p)); assertNull(RunTargets.modeOf("- 30m 61-65%"))
    }

    @Test fun powerOnlyStepsGetTheHrRangeOfTheirRole() {
        val d = "Warmup\n- 10m 61-65% press lap\n\n- 60m 64-67%\n- 60m 67-70%\n\nCooldown\n- 10m 61-65% press lap"
        assertEquals("Warmup\n- 10m 59-64% HR (61-65%FMP) press lap\n\n- 60m 60-70% HR (64-67%FMP)\n- 60m 67-73% HR (67-70%FMP)\n\nCooldown\n- 10m 59-66% HR (61-65%FMP) press lap",
            RunTargets.convert("120m E-Steady", d, H))
        assertEquals("2x\n- 30m 59-64.5% HR (61-65%FMP)", RunTargets.convert("60m Easy", "2x\n- 30m 61-65%", H))
        // an edited Settings range is used
        val r = RunTargets.Ranges(RunTargets.DEFAULT_HR + (RunTargets.Role.EASY to "58-63"), RunTargets.DEFAULT_POWER)
        assertEquals("- 30m 58-63% HR (61-65%FMP)", RunTargets.convert("Easy", "- 30m 61-65%", H, r))
    }

    @Test fun hrOnlyStepsGetThePowerNoteOfTheirRole() {
        val d = "Warmup\n- 10m 59-64% HR press lap\n\n- 60m 60-70% HR\n- 60m 67-73% HR\n\nCooldown\n- 10m 59-66% HR"
        val out = RunTargets.convert("E-Steady", d, H)
        assertTrue(out.contains("- 60m 60-70% HR (64-67%FMP)") && out.contains("- 60m 67-73% HR (67-70%FMP)") && out.contains("- 10m 59-66% HR (61-65%FMP)"))
        // the app's bars read the same power from it
        assertEquals(listOf("61–65%FMP", "64–67%FMP", "67–70%FMP", "61–65%FMP"), PowerBars.parseDescription(out).map { it.note?.text() })
    }
}
