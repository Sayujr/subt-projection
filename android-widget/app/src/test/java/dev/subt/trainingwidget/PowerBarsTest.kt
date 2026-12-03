package dev.subt.trainingwidget

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Power for HR-targeted runs: the parser, the bands and the texts (pure; no Android). */
class PowerBarsParseTest {
    private val outBack = "2x\n- 30m 59-64.5% HR (61-65%FMP) press lap"
    private val eSteady = "Warmup\n- 10m 59-64% HR (61-65%FMP) press lap\n\n- 60m 60-70% HR (64-67%FMP) press lap\n- 60m 67-73% HR (67-70%FMP) press lap\n\nCooldown\n- 10m 59-66% HR (61-65%FMP) press lap"

    @Test fun notesAreBracketedRangesWithALabelRightAfterThePercent() {
        val a = PowerBars.noteIn("- 30m 59-64.5% HR (61-65%FMP) press lap")!!
        assertEquals(61.0, a.lo, 0.0); assertEquals(65.0, a.hi, 0.0); assertEquals("FMP", a.label)
        assertEquals("61–65%FMP", a.text())
        val b = PowerBars.noteIn("- 10m 85-90% HR (Med Int 91-94%SSp)")!!
        assertEquals(91.0, b.lo, 0.0); assertEquals(94.0, b.hi, 0.0); assertEquals("SSp", b.label)
        // the HR range outside brackets is not a power note, and neither is a bracket without a label right after the %
        assertNull(PowerBars.noteIn("- 30m 59-64.5% HR press lap"))
        assertNull(PowerBars.noteIn("- 30m 59-64.5% HR (61-65% FMP)"))
        assertNull(PowerBars.noteIn("- 30m (easy)"))
        assertEquals(62.5, PowerBars.noteIn("- 5m (62.5-66%FMP)")!!.lo, 0.0)
    }

    @Test fun stepLengths() {
        assertEquals(1800, PowerBars.secondsIn("- 30m 59-64.5% HR (61-65%FMP)"))
        assertEquals(3600, PowerBars.secondsIn("- 1h 60% HR"))
        assertEquals(630, PowerBars.secondsIn("- 10m30s 60% HR"))
        assertEquals(45, PowerBars.secondsIn("- 45s 120%"))
        assertEquals(0, PowerBars.secondsIn("Warmup"))
    }

    @Test fun outAndBackExpandsTheRepeat() {
        val s = PowerBars.parseDescription(outBack)
        assertEquals(2, s.size)
        assertTrue(s.all { it.seconds == 1800 && it.note?.text() == "61–65%FMP" })
    }

    @Test fun eSteadyKeepsOneNotePerStepInOrder() {
        val s = PowerBars.parseDescription(eSteady)
        assertEquals(listOf(600, 3600, 3600, 600), s.map { it.seconds })
        assertEquals(listOf("61–65%FMP", "64–67%FMP", "67–70%FMP", "61–65%FMP"), s.map { it.note?.text() })
    }

    @Test fun repeatsEndAtTheBlankLineAndHeadersAreSkipped() {
        val d = "Warmup\n- 10m 50-60% HR\n\nMain Set 3x\n- 10m 88-91% (Med Int 91-94%SSp)\n- 2m 50% HR\n\nCooldown\n- 5m 50% HR"
        val s = PowerBars.parseDescription(d)
        assertEquals(1 + 3 * 2 + 1, s.size)
        assertEquals(listOf(600, 600, 120, 600, 120, 600, 120, 300), s.map { it.seconds })
        assertEquals(listOf(false, true, false, true, false, true, false, false), s.map { it.note != null })
        assertEquals(0, PowerBars.parseDescription(null).size); assertEquals(0, PowerBars.parseDescription("  ").size)
    }

    @Test fun notesMatchPlannedStepsInOrder() {
        val steps = PowerBars.parseDescription(eSteady)
        assertEquals(steps.map { it.note }, PowerBars.matchNotes(listOf(600, 3600, 3600, 600), steps))
        // a count that differs (an extra step in the plan): each planned step takes the next description step of the same length
        val m = PowerBars.matchNotes(listOf(600, 3600, 3600, 3600, 600), steps)
        assertEquals("64–67%FMP", m[1]!!.text()); assertEquals("67–70%FMP", m[2]!!.text()); assertNull(m[3]); assertEquals("61–65%FMP", m[4]!!.text())
    }

    @Test fun approvedPowerBandsOnly() {
        assertEquals(PowerBars.Band.EASY, PowerBars.bandOf(74.9)); assertEquals(PowerBars.Band.STEADY, PowerBars.bandOf(75.0))
        assertEquals(PowerBars.Band.STEADY, PowerBars.bandOf(87.9)); assertEquals(PowerBars.Band.SUBT, PowerBars.bandOf(88.0))
        assertEquals(PowerBars.Band.SUBT, PowerBars.bandOf(97.9)); assertEquals(PowerBars.Band.THRESHOLD, PowerBars.bandOf(98.0))
        assertEquals(PowerBars.Band.THRESHOLD, PowerBars.bandOf(105.0)); assertEquals(PowerBars.Band.ABOVE, PowerBars.bandOf(105.1))
        assertEquals(listOf("Easy", "Steady", "SubT", "Threshold", "Above CP"), PowerBars.Band.entries.map { it.label })
        assertEquals("no FatMax / LT1 marks, only the five bands", 5, PowerBars.Band.entries.size)
    }

    @Test fun scaleShowsTargetAverageAndNeighbouringBands() {
        // easy 61-65 % with the average at 63 %: bands Easy, Steady and SubT all show
        val (lo, hi) = PowerBars.scale(61.0, 65.0, 63.0)
        assertTrue("$lo..$hi", lo <= 49 && hi >= lo + 50)
        assertEquals(listOf(PowerBars.Band.EASY, PowerBars.Band.STEADY, PowerBars.Band.SUBT), PowerBars.visibleBands(lo, hi).map { it.first }.take(3))
        // an average far outside the target stays on the bar
        val (l2, h2) = PowerBars.scale(88.0, 91.0, 109.0)
        assertTrue(109.0 in l2..h2 && 88.0 in l2..h2)
        assertEquals(0.0, PowerBars.frac(10.0, l2, h2), 0.0); assertEquals(1.0, PowerBars.frac(500.0, l2, h2), 0.0)
        // the Easy band fallback has no lower edge to fit
        val (l3, h3) = PowerBars.scale(0.0, 75.0, 66.0, easyBand = true)
        assertTrue(l3 >= 40 && h3 >= 90)
        // the visible parts of the bar add up to the whole bar
        val parts = PowerBars.visibleBands(l2, h2)
        assertEquals(0.0, parts.first().second, 1e-9); assertEquals(1.0, parts.last().third, 1e-9)
        for ((a, b) in parts.zipWithNext()) assertEquals(a.third, b.second, 1e-9)
    }

    @Test fun rewritingNeverChangesStepLengths() {
        // the same steps with HR + the power as a note: allowed
        val before = "2x\n- 30m 61-65%"
        assertTrue(PowerBars.sameStepLengths(before, "2x\n- 30m 57-75% HR (61-65%FMP)"))
        assertTrue(PowerBars.sameStepLengths("- 60m 64-67%", "- 60m 57-75% HR (64-67%FMP)"))
        // a shorter or longer step, or a different count of steps: refused
        assertFalse(PowerBars.sameStepLengths(before, "2x\n- 25m 61-65%"))
        assertFalse(PowerBars.sameStepLengths(before, "- 60m 57-75% HR"))
        assertFalse(PowerBars.sameStepLengths("- 60m 64-67%", "- 30m 64-67%\n- 30m 64-67%"))
        // 60m split in 2 for out-and-back is the same total but different steps: that is a rewrite that needs a "go", not a silent one
        assertFalse(PowerBars.sameStepLengths("- 60m 61-65%", "2x\n- 30m 61-65%"))
    }

    @Test fun textsMatchTheMockup() {
        assertEquals("61–65%FMP", PowerBars.targetTitle(PowerBars.Note(61.0, 65.0, "FMP"), 213.5, 227.5, 350.0, false))
        assertEquals("88–91%", PowerBars.targetTitle(null, 308.0, 318.5, 350.0, false))
        assertEquals("Easy <75%", PowerBars.targetTitle(null, 0.0, 262.5, 350.0, true))
        assertEquals("HR 127 · under 130 ✓" to true, PowerBars.hrLine(127.0, 114.0, 130.0, 0.9, 0.0, upperOnly = true))
        assertEquals("HR 131 · 9% over 130" to false, PowerBars.hrLine(131.0, 114.0, 130.0, 0.9, 0.09, upperOnly = true))
        assertEquals("HR 164 · 91% in 155–172" to true, PowerBars.hrLine(164.0, 155.0, 172.0, 0.91, 0.04, upperOnly = false))
        assertEquals("HR 176", PowerBars.hrLine(176.0, null, null, null, null, false).first)
    }
}

/** The same through the workout detail: the plan's power from the notes, the Easy band without one, SubT / TT untouched. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PowerBarsPlanTest {
    private fun plan(doc: org.json.JSONObject, desc: String?, run: Boolean = true): List<WorkoutDetail.Plan> {
        val base = WorkoutDetail.flattenPlan(doc, 350.0, 194.0, 172.0)
        val notes = PowerBars.matchNotes(base.map { it.seconds }, PowerBars.parseDescription(desc))
        return if (run) WorkoutDetail.flattenPlan(doc, 350.0, 194.0, 172.0, notes, easyFallback = true) else base
    }

    @Test fun outAndBackTakesItsPowerFromTheNote() {
        val p = plan(Fixture.outBackDoc(), Fixture.DESC_OUT_BACK)
        assertEquals(2, p.size)
        for (st in p) {
            assertEquals(WorkoutDetail.Kind.WORK, st.kind)
            assertEquals(213.5, st.loW!!, 0.01); assertEquals(227.5, st.hiW!!, 0.01)          // 61–65 % of CP 350
            assertFalse("power now, not HR", st.hrTarget); assertFalse(st.easyBand)
            assertEquals("FMP", st.note!!.label)
            assertEquals(0.59 * 194, st.hrLo!!, 0.01); assertEquals(0.645 * 194, st.hrHi!!, 0.01)   // the HR stays as the second line
        }
        assertEquals(2, p[0].reps); assertEquals(p[0].group, p[1].group)
    }

    @Test fun eSteadyBlocksEachGetTheirOwnNote() {
        val p = plan(Fixture.eSteadyDoc(), Fixture.DESC_E_STEADY)
        assertEquals(listOf(WorkoutDetail.Kind.WARMUP, WorkoutDetail.Kind.WORK, WorkoutDetail.Kind.WORK, WorkoutDetail.Kind.COOLDOWN), p.map { it.kind })
        assertEquals(0.64 * 350, p[1].loW!!, 0.01); assertEquals(0.67 * 350, p[1].hiW!!, 0.01)
        assertEquals(0.67 * 350, p[2].loW!!, 0.01); assertEquals(0.70 * 350, p[2].hiW!!, 0.01)
        assertEquals(0.61 * 350, p[0].loW!!, 0.01); assertEquals(0.65 * 350, p[3].hiW!!, 0.01)
    }

    @Test fun noNoteMeansTheApprovedEasyBand() {
        val p = plan(Fixture.outBackDoc(), null)
        for (st in p) { assertTrue(st.easyBand); assertEquals(0.0, st.loW!!, 0.0); assertEquals(0.75 * 350, st.hiW!!, 0.01); assertEquals(WorkoutDetail.Kind.WORK, st.kind); assertNull(st.note) }
    }

    @Test fun bikeAndOtherNonRunHrTargetsStayHeartRate() {
        val p = plan(Fixture.outBackDoc(), Fixture.DESC_OUT_BACK, run = false)
        assertTrue(p.all { it.hrTarget && it.note == null && !it.easyBand })
    }

    @Test fun planWithItsOwnPowerTargetsIsUntouched() {
        val raw = Fixture.workoutRaw()
        val p = WorkoutDetail.flattenPlan(raw.getJSONObject("e").getJSONObject("workout_doc"), 350.0, 194.0, 172.0, notes = listOf(PowerBars.Note(61.0, 65.0, "FMP")), easyFallback = true)
        assertTrue(p.none { it.note != null || it.easyBand })
        assertEquals(0.90 * 350, p.first { it.kind == WorkoutDetail.Kind.WORK }.loW!!, 0.01)
    }

    @Test fun aStepWithHrAndPowerUsesThePower() {
        val step = org.json.JSONObject().put("duration", 600).put("power", org.json.JSONObject().put("start", 88).put("end", 91).put("units", "%ftp"))
            .put("hr", org.json.JSONObject().put("start", 155).put("end", 172).put("units", "bpm"))
        val p = WorkoutDetail.flattenPlan(org.json.JSONObject().put("steps", org.json.JSONArray().put(step)), 350.0, 194.0, 172.0, easyFallback = true)
        assertFalse(p[0].hrTarget); assertFalse(p[0].easyBand); assertEquals(0.88 * 350, p[0].loW!!, 0.01)
        assertEquals(155.0, p[0].hrLo!!, 0.0); assertEquals(172.0, p[0].hrHi!!, 0.0)
    }

    @Test fun workoutDetailJudgesEachStepAgainstItsNote() {
        val det = WorkoutDetail.fromRaw(Fixture.outBackRaw(), null, powerBars = true)
        assertTrue(det.hasTargets)
        val works = det.steps.filter { it.isWork }
        assertEquals(2, works.size)
        assertTrue(works.all { it.derivedPower && !it.hrTarget })
        assertEquals(213.5, works[0].loW!!, 0.01)
        assertEquals("Out: 221 W is inside 61–65 %", 0, works[0].vsTarget)
        assertEquals("Back: 232 W is above 65 %", 1, works[1].vsTarget)
        assertNotNull(works[0].inT); assertTrue("most of the out leg sat in range", works[0].inT!! > 0.6)
        // heart rate is the second line: out stays under the ceiling, back runs over it
        assertEquals(0.645 * 194, works[0].hrHiT!!, 0.01)
        assertTrue(works[0].hrOverT!! < 0.05); assertTrue(works[1].hrOverT!! > 0.5)
        val (t0, ok0) = PowerBars.hrLine(works[0].hr.avg, works[0].hrLoT, works[0].hrHiT, works[0].hrInT, works[0].hrOverT, upperOnly = true)
        assertTrue(t0, t0.startsWith("HR 119 · under 125") && ok0 == true)
        assertTrue(PowerBars.hrLine(works[1].hr.avg, works[1].hrLoT, works[1].hrHiT, works[1].hrInT, works[1].hrOverT, true).second == false)
        assertTrue(WorkoutDetail.isOutAndBack(det))
        assertTrue("Completed vs plan shows for notes", WorkoutDetail.showVsPlan(det))
        assertFalse(WorkoutDetail.isOutAndBack(WorkoutDetail.fromRaw(Fixture.eSteadyRaw(), null, powerBars = true)))
        assertFalse(WorkoutDetail.isOutAndBack(WorkoutDetail.fromRaw(Fixture.workoutRaw(), null)))
    }

    @Test fun eSteadyRunHasPowerBlocksAndNoNoteRunFallsBackToEasy() {
        val det = WorkoutDetail.fromRaw(Fixture.eSteadyRaw(), null, powerBars = true)
        val works = det.steps.filter { it.isWork }
        assertEquals(2, works.size)
        assertEquals(0.64 * 350, works[0].loW!!, 0.01); assertEquals(0.70 * 350, works[1].hiW!!, 0.01)
        assertEquals(0, works[0].vsTarget); assertEquals(0, works[1].vsTarget)
        val plain = WorkoutDetail.fromRaw(Fixture.outBackRaw(description = null), null, powerBars = true)
        assertTrue(plain.steps.filter { it.isWork }.all { it.easyBand && it.hiW!! == 0.75 * 350 })
        // a SubT workout keeps its own planned targets
        assertTrue(WorkoutDetail.fromRaw(Fixture.workoutRaw(), null, powerBars = true).steps.none { it.derivedPower })
        // without powerBars (coach, run rating, zones) the plan stays heart-rate judged, as before
        val old = WorkoutDetail.fromRaw(Fixture.outBackRaw(), null)
        assertTrue(old.steps.filter { it.isWork }.all { it.hrTarget && !it.derivedPower })
    }
}
