package dev.subt.trainingwidget

import dev.subt.trainingwidget.StepSections.Section
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Made-up workout texts in intervals.icu's format. */
class StepSectionsTest {
    private fun sections(desc: String) = StepSections.steps(desc).map { it.section }
    private fun changed(r: StepSections.Result): String { assertTrue("expected a change, got $r", r is StepSections.Result.Changed); return (r as StepSections.Result.Changed).text }
    private fun stepLine(desc: String, n: Int) = StepSections.steps(desc)[n].index

    // the known bug: a note line containing "warmup" turns the main 5 km step into a warm-up
    private val noteBug = """
        5K TT setting new baseline
        Proper warmup first, 10-15m easy
        - 5km 100-104% (365-379W)

        - 10m Z1 HR cooldown
    """.trimIndent()

    @Test fun noteLineReadsAsWarmupHeading() {
        assertEquals(listOf(Section.WARMUP, Section.MAIN), sections(noteBug))
    }

    @Test fun noteLineIsRewordedSoTheStepIsWork() {
        val out = changed(StepSections.move(noteBug, stepLine(noteBug, 0), Section.MAIN))
        assertEquals(listOf(Section.MAIN, Section.MAIN), sections(out))
        assertTrue(out.contains("Proper easy start first, 10-15m easy"))
        assertFalse(out.lowercase().contains("warm"))
        assertTrue(PowerBars.sameStepLengths(noteBug, out))
        // what the app itself reads agrees
        assertTrue(PowerBars.parseDescription(out).none { it.warm })
    }

    private val classic = """
        Warmup
        - 15m 60-70%
        - 5km 95-100%
        - 5m 65%

        Cooldown
        - 10m 60%
    """.trimIndent()

    @Test fun headingStepInMiddleMovesOutAndOthersKeepTheirSection() {
        val out = changed(StepSections.move(classic, stepLine(classic, 1), Section.MAIN))
        assertEquals(listOf(Section.WARMUP, Section.MAIN, Section.WARMUP, Section.COOLDOWN), sections(out))
        assertEquals("""
            Warmup
            - 15m 60-70%

            Main set
            - 5km 95-100%

            Warmup
            - 5m 65%

            Cooldown
            - 10m 60%
        """.trimIndent(), out)
        assertTrue(PowerBars.sameStepLengths(classic, out))
    }

    @Test fun bareHeadingIsNotRewordedButSplit() {
        val d = "Warmup\n- 5km 95-100%\n\n- 10m 60%"
        val out = changed(StepSections.move(d, stepLine(d, 0), Section.MAIN))
        assertTrue(out.startsWith("Warmup\n"))
        assertEquals(listOf(Section.MAIN, Section.MAIN), sections(out))
    }

    @Test fun moveIntoWarmup() {
        val d = """
            - 15m 60-70%
            - 4x1km wait
            Main set 4x
            - 1km 105%
            - 2m 50%

            - 10m 60%
        """.trimIndent()
        val out = changed(StepSections.move(d, stepLine(d, 0), Section.WARMUP))
        assertEquals(Section.WARMUP, sections(out)[0])
        assertEquals(sections(d).drop(1), sections(out).drop(1))
        assertTrue(out.startsWith("Warmup\n- 15m 60-70%\n\nMain set\n"))
    }

    @Test fun moveIntoCooldownAtTheEnd() {
        val d = "Warmup\n- 10m 60%\n\nMain set 3x\n- 5m 95%\n- 1m 50%\n\n- 10m 60%"
        val out = changed(StepSections.move(d, stepLine(d, 3), Section.COOLDOWN))
        assertEquals(listOf(Section.WARMUP, Section.MAIN, Section.MAIN, Section.COOLDOWN), sections(out))
        assertTrue(out.endsWith("\nCooldown\n- 10m 60%"))
        assertTrue(PowerBars.sameStepLengths(d, out))
    }

    @Test fun warmupStepToCooldownKeepsTheRestInWarmup() {
        val out = changed(StepSections.move(classic, stepLine(classic, 1), Section.COOLDOWN))
        assertEquals(listOf(Section.WARMUP, Section.COOLDOWN, Section.WARMUP, Section.COOLDOWN), sections(out))
    }

    @Test fun alreadyRight() {
        assertEquals(StepSections.Result.Already, StepSections.move(classic, stepLine(classic, 0), Section.WARMUP))
    }

    @Test fun repeatedStepCannotMoveAlone() {
        val d = "Warmup\n- 10m 60%\n\n3x\n- 5m 95%\n- 1m 50%"
        assertTrue(StepSections.move(d, stepLine(d, 1), Section.WARMUP) is StepSections.Result.Cannot)
        assertEquals(StepSections.Result.Already, StepSections.move(d, stepLine(d, 2), Section.MAIN))
    }

    @Test fun notAStepLine() {
        assertTrue(StepSections.move(classic, 0, Section.MAIN) is StepSections.Result.Cannot)
        assertTrue(StepSections.move(classic, 99, Section.MAIN) is StepSections.Result.Cannot)
    }

    @Test fun cooldownNoteReworded() {
        val d = "- 20m 90%\nEasy cool down after, walk if needed\n- 10m 60%"
        assertEquals(listOf(Section.MAIN, Section.COOLDOWN), sections(d))
        val out = changed(StepSections.move(d, stepLine(d, 1), Section.MAIN))
        assertEquals(listOf(Section.MAIN, Section.MAIN), sections(out))
        assertTrue(out.contains("Easy easy finish after"))
    }

    @Test fun runOrderExpandsRepeats() {
        val d = "Warmup\n- 10m 60%\n\n3x\n- 5m 95%\n- 1m 50%\n\n- 10m 60%"
        val order = StepSections.runOrder(d)
        assertEquals(listOf(1, 4, 5, 4, 5, 4, 5, 7), order.map { it.first })
        assertEquals(listOf(600, 300, 60, 300, 60, 300, 60, 600), order.map { it.second })
    }

    @Test fun lineOfPlanStepByPositionOrBySeconds() {
        val d = "Warmup\n- 10m 60%\n\n3x\n- 5m 95%\n- 1m 50%\n\n- 10m 60%"
        assertEquals(4, StepSections.lineOfPlanStep(d, listOf(600, 300, 60, 300, 60, 300, 60, 600), 3))
        assertEquals(7, StepSections.lineOfPlanStep(d, listOf(600, 300, 60, 300, 60, 300, 60, 600), 7))
        // a plan with one step fewer: matched by length
        assertEquals(7, StepSections.lineOfPlanStep(d, listOf(600, 300, 60, 300, 60, 600), 5))
        assertNull(StepSections.lineOfPlanStep(d, listOf(600, 300), 5))
        assertNull(StepSections.lineOfPlanStep("", listOf(600), 0))
    }

    @Test fun rewordLeavesNoHeadingWords() {
        assertEquals("Proper easy start first, 10-15m easy", StepSections.reword("Proper warmup first, 10-15m easy"))
        assertEquals("Easy start", StepSections.reword("Warm-up"))
        assertTrue(StepSections.isBareHeading("Warmup:"))
        assertTrue(StepSections.isBareHeading("  Cool down "))
        assertFalse(StepSections.isBareHeading("Proper warmup first"))
    }

    @Test fun sectionForKinds() {
        assertEquals(Section.WARMUP, StepSections.sectionFor(WorkoutDetail.Kind.WARMUP))
        assertEquals(Section.COOLDOWN, StepSections.sectionFor(WorkoutDetail.Kind.COOLDOWN))
        assertEquals(Section.MAIN, StepSections.sectionFor(WorkoutDetail.Kind.WORK))
        assertEquals(Section.MAIN, StepSections.sectionFor(WorkoutDetail.Kind.TEST))
        assertEquals(Section.MAIN, StepSections.sectionFor(WorkoutDetail.Kind.RECOVERY))
    }
}
