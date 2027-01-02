package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The long-run report maths, with made-up numbers only. */
class LongRunMathTest {
    @Test fun whichRunsGetTheReportAndThePrompt() {
        assertTrue(LongRunMath.isLongRun("Run", "Sunday long", 5400))
        assertFalse(LongRunMath.isLongRun("Run", "Sunday long", 5300))
        assertFalse(LongRunMath.isLongRun("Ride", "Long ride", 9000))
        assertFalse(LongRunMath.isLongRun("Run", "SubT 3x10", 6000))
        assertTrue(LongRunMath.carbsPrompt("Run", "Easy", 4500, race = false))
        assertFalse(LongRunMath.carbsPrompt("Run", "Easy", 3600, race = false))
        assertTrue(LongRunMath.carbsPrompt("Run", "5k race", 1200, race = true))
        assertTrue(LongRunMath.carbsPrompt("Run", "10k TT", 2400, race = false))
        assertFalse(LongRunMath.carbsPrompt("Run", "SubT 3x10", 5000, race = false))
    }

    @Test fun streamNamesForGroundContactAndFormPower() {
        assertEquals("gct", LongRunMath.streamKind("GroundContactTime", null))
        assertEquals("gct", LongRunMath.streamKind("StrydGroundTime", null))
        assertEquals("gct", LongRunMath.streamKind("x123", "Ground Time"))
        assertEquals("formpower", LongRunMath.streamKind("FormPower", null))
        assertNull(LongRunMath.streamKind("GroundContactTimeBalance", null))
        assertNull(LongRunMath.streamKind("WattsonGCTChest", null))
        assertNull(LongRunMath.streamKind("watts", null))
        // seconds are turned into ms
        assertEquals(240.0, LongRunMath.gctToMs(listOf(0.24, 0.25, null))[0]!!, 1e-9)
        assertEquals(240.0, LongRunMath.gctToMs(listOf(240.0, 250.0))[0]!!, 1e-9)
    }

    @Test fun dutyFactorIsContactTimesCadence() {
        // 240 ms at 180 steps/min: 0.24 × 180 / 60 = 72%
        assertEquals(72.0, LongRunMath.dutyFactor(240.0, 180.0), 1e-9)
    }

    /** A flat 60-min run at 250 W: GCT 240 → 252 ms in the last 20%, heart rate 140 throughout, power fading late at the same HR. */
    private fun run(n: Int = 3600, lateWatts: Double = 250.0, lateGct: Double = 252.0, withGct: Boolean = true): LongRunMath.Streams {
        val late = n - n / 5
        return LongRunMath.Streams(
            watts = List(n) { if (it >= late) lateWatts else 250.0 },
            hr = List(n) { 140.0 },
            spm = List(n) { 180.0 },
            gctMs = if (withGct) List(n) { if (it >= late) lateGct else 240.0 } else emptyList(),
            formPower = List(n) { if (it >= late) 65.0 else 60.0 },
            vel = List(n) { 3.0 },
        )
    }

    @Test fun earlyVsLateAtMatchedPower() {
        val el = LongRunMath.earlyLate(run(), kg = 60.0)
        assertEquals(72.0, el.duty!!.first, 1e-6)
        assertEquals(75.6, el.duty!!.last, 1e-6)       // 0.252 × 180 / 60
        assertEquals(3.6, el.dutyDrift!!, 1e-6)
        assertEquals(240.0, el.gct!!.first, 1e-6)
        assertEquals(180.0, el.cadence!!.last, 1e-6)
        assertEquals(24.0, el.formRatio!!.first, 1e-6) // 60 / 250
        assertEquals(26.0, el.formRatio!!.last, 1e-6)
        assertEquals(3.0 / (250.0 / 60.0), el.effectiveness!!.first, 1e-9)
        assertEquals(0.0, el.latePowerPct!!, 1e-9)
        assertEquals(140.0, el.hrRef!!, 1e-9)
    }

    @Test fun latePowerAtSameHeartRate() {
        // 240 W late at the same 140 bpm: −4%
        val el = LongRunMath.earlyLate(run(lateWatts = 240.0), kg = null)
        assertEquals(-4.0, el.latePowerPct!!, 1e-6)
        // power left the ±5% band late, so the power-matched rows have no late samples
        assertNull(LongRunMath.earlyLate(run(lateWatts = 200.0), null).duty)
        assertNull("no weight, no effectiveness", el.effectiveness)
    }

    @Test fun missingStreamsHideTheirRows() {
        val el = LongRunMath.earlyLate(run(withGct = false), 60.0)
        assertNull(el.duty); assertNull(el.gct); assertNull(el.dutyDrift)
        assertNotNull(el.cadence)
        assertNull("too short", LongRunMath.earlyLate(run(n = 300), 60.0).powerAtHr)
    }

    @Test fun hillsAreLeftOut() {
        val n = 3600
        val base = run(n)
        // the last 20% climbs 5% grade: no flat seconds there
        val dist = List(n) { it * 3.0 }
        val alt = List(n) { if (it >= n - n / 5) (it - (n - n / 5)) * 0.15 else 0.0 }
        val el = LongRunMath.earlyLate(base.copy(alt = alt, dist = dist), 60.0)
        assertNull(el.duty)
        val flat = LongRunMath.earlyLate(base.copy(alt = List(n) { 10.0 }, dist = dist), 60.0)
        assertNotNull(flat.duty)
    }

    @Test fun heldBar() {
        assertEquals(1.0, LongRunMath.held(LongRunMath.Cmp(100.0, 100.0)), 1e-9)
        assertEquals(0.5, LongRunMath.held(LongRunMath.Cmp(100.0, 95.0)), 1e-9)
        assertEquals(0.05, LongRunMath.held(LongRunMath.Cmp(100.0, 70.0)), 1e-9)
    }

    @Test fun bestFiveMinAfterWork() {
        // 60 kg: 10 kJ/kg = 600 kJ = 2400 s at 250 W; then a 5-min effort at 300 W
        val w = List(2400) { 250.0 } + List(300) { 300.0 } + List(600) { 250.0 }
        assertEquals(300.0, LongRunMath.bestAfter(w, 60.0, 0.0)!!, 1e-9)
        assertEquals(300.0, LongRunMath.bestAfter(w, 60.0, 10.0)!!, 1e-9)
        // after 12 kJ/kg (720 kJ = 2880 s at 250, i.e. past the effort) only 250 W is left
        assertEquals(250.0, LongRunMath.bestAfter(w, 60.0, 12.0)!!, 1e-9)
        // never reached 20 kJ/kg
        assertNull(LongRunMath.bestAfter(w, 60.0, 20.0))
        assertNull(LongRunMath.bestAfter(List(200) { 250.0 }, 60.0, 0.0))
    }

    @Test fun durabilityAcrossRuns() {
        val d = LongRunMath.durability(listOf(Triple(372.0, 351.0, null), Triple(360.0, 340.0, 329.0)))!!
        assertEquals(372.0, d.fresh, 1e-9)
        assertEquals(-5.645, d.drop10!!, 0.01)
        assertEquals(-11.56, d.drop20!!, 0.01)
        assertEquals("Drop: −6% after 10 · −12% after 20 kJ/kg (≈6 / 12 mi, 10 / 20 km)", LongRunMath.dropText(d))
        assertEquals("Drop: −6% after 10 kJ/kg (≈6 mi, 10 km)", LongRunMath.dropText(LongRunMath.Durab(372.0, 351.0, null)))
        assertNull(LongRunMath.durability(listOf(Triple(null, null, null))))
    }

    @Test fun fuelingNumbers() {
        assertEquals(50.0, LongRunMath.gph(105.0, 7560)!!, 1e-9)   // 105 g in 2h06
        assertNull(LongRunMath.gph(null, 3600))
        assertEquals(105, LongRunMath.gramsFor(50, 7560))
        assertEquals(105, LongRunMath.itemsGrams(mapOf("Gel" to 3, "Drink" to 1)))
        // gut training: +10 after a stomach score of 3 or less, else hold; capped at 90
        assertEquals(60, LongRunMath.nextGph(50.0, 2))
        assertEquals(50, LongRunMath.nextGph(50.0, 5))
        assertEquals(50, LongRunMath.nextGph(51.0, null))
        assertEquals(90, LongRunMath.nextGph(88.0, 1))
        assertNull(LongRunMath.nextGph(null, 1))
    }

    @Test fun wattsonFuelEvery25Min() {
        assertTrue(LongRunMath.fuelRun(5400)); assertFalse(LongRunMath.fuelRun(4800))
        assertFalse(LongRunMath.fuelDue(1499, 0))
        assertTrue(LongRunMath.fuelDue(1500, 0))
        assertFalse(LongRunMath.fuelDue(2000, 1))
        assertTrue(LongRunMath.fuelDue(3000, 1))
    }

    @Test fun rpeModelAndFatigueFlag() {
        // RPE = 0.1 × %CP − 4 exactly
        val pts = listOf(60.0, 65.0, 70.0, 75.0, 80.0, 85.0).map { it to 0.1 * it - 4 }
        val f = LongRunMath.fit(pts)!!
        assertEquals(-4.0, f.a, 1e-9); assertEquals(0.1, f.b, 1e-9)
        assertEquals(2.8, f.at(68.0), 1e-9)
        assertNull(LongRunMath.fit(pts.take(5)))
        assertNull("no spread of power", LongRunMath.fit(List(8) { 70.0 to 3.0 }))
        assertEquals(4, LongRunMath.harderStreak(listOf(-1.0, 0.6, 0.8, 1.0, 0.5)))
        assertTrue(LongRunMath.fatigueFlag(listOf(0.6, 0.8, 1.0, 0.5)))
        assertFalse(LongRunMath.fatigueFlag(listOf(0.6, 0.8, 0.2, 0.5)))
        assertTrue(LongRunMath.steady("Easy", 3000, false, 0.70))
        assertFalse(LongRunMath.steady("SubT 3x10", 3000, false, 0.80))
        assertFalse(LongRunMath.steady("Easy", 3000, true, 0.70))
        assertFalse(LongRunMath.steady("Easy", 600, false, 0.70))
    }

    @Test fun sessionRpePrefersIntervals() {
        assertEquals(500.0, LongRunMath.sessionRpe(500.0, 4, 3600)!!, 1e-9)
        assertEquals(240.0, LongRunMath.sessionRpe(null, 4, 3600)!!, 1e-9)
        assertNull(LongRunMath.sessionRpe(null, null, 3600))
    }

    @Test fun usualAndTones() {
        assertEquals(6.5, LongRunMath.usual(listOf(1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 7.0, 8.0, 9.0, 10.0))!!, 1e-9)   // last 8: 3..10
        assertNull(LongRunMath.usual(listOf(null, null)))
        assertEquals(LongRunMath.Tone.GOOD, LongRunMath.tone(4.2, 5.6, lowerBetter = true, tol = 2.0))
        assertEquals(LongRunMath.Tone.WARN, LongRunMath.tone(6.0, 5.0, true, 2.0))
        assertEquals(LongRunMath.Tone.BAD, LongRunMath.tone(4.0, 3.0, true, 1.0))
        assertEquals(LongRunMath.Tone.GOOD, LongRunMath.tone(-3.0, -5.0, lowerBetter = false, tol = 3.0))
        assertEquals(LongRunMath.Tone.NONE, LongRunMath.tone(1.0, null, true, 1.0))
    }

    @Test fun reportCard() {
        val past = List(8) { LongRunMath.RunVals(decoupling = 5.6, dutyDrift = 1.5, latePower = -5.0, gph = 40.0, stomach = 3, rpe = 3) }
        val cur = LongRunMath.RunVals(decoupling = 4.2, dutyDrift = 1.0, latePower = -3.0, gph = 50.0, stomach = 2, rpe = 4)
        val rows = LongRunMath.reportRows(cur, past, aimGph = 60)
        assertEquals(listOf("dec", "duty", "late", "carbs", "stomach", "rpe"), rows.map { it.id })
        assertEquals("4.2%", rows[0].value); assertEquals("↓ 1.4 vs avg", rows[0].note)
        assertEquals("+1.0 pts", rows[1].value); assertEquals("↓ 0.5", rows[1].note)
        assertEquals("−3%", rows[2].value); assertEquals("usual −5%", rows[2].note)
        assertEquals("aim 60", rows[3].note); assertEquals(LongRunMath.Tone.WARN, rows[3].tone)
        assertEquals("fine", rows[4].note)
        assertEquals("usual 3", rows[5].note); assertEquals(LongRunMath.Tone.BAD, rows[5].tone)
        // better: dec, duty, late, stomach; not carbs (under aim) or RPE
        assertEquals("Durable day · 4 of 6 better than usual", LongRunMath.summary(rows))
        assertEquals("Decoupling 4.2% · duty +1.0 · late power −3%", LongRunMath.keyLine(cur))
        val tips = LongRunMath.tips(rows, cur, LongRunMath.nextGph(cur.gph, cur.stomach))
        assertEquals("Fuel 60 g/h (gut training +10)", tips[0])
        assertTrue(tips.contains("Felt harder than usual: keep it easy"))
        assertEquals("Tap a row for its full trend", tips.last())
    }

    @Test fun reportWithoutStreamsOrLogs() {
        val rows = LongRunMath.reportRows(LongRunMath.RunVals(decoupling = 3.0), emptyList(), null)
        // no duty / late rows without their streams; carbs, stomach and RPE ask to be added
        assertEquals(listOf("dec", "carbs", "stomach", "rpe"), rows.map { it.id })
        assertTrue(rows.drop(1).all { it.missing })
        assertNull(LongRunMath.dayWord(rows))
        assertTrue(LongRunMath.tips(rows, LongRunMath.RunVals(decoupling = 3.0), null)[0].startsWith("Log carbs"))
    }

    @Test fun powerCurvePointAndNote() {
        val secs = listOf(60, 120, 300, 600); val w = listOf(450.0, 400.0, 372.0, 340.0)
        assertEquals(372.0, LongRunMath.curveAt(secs, w, 300)!!, 1e-9)
        assertNull(LongRunMath.curveAt(listOf(60, 600), listOf(450.0, 340.0), 300))
        assertTrue(LongRunMath.ratioNote(1.09).contains("VO2"))
        assertEquals("balanced", LongRunMath.ratioNote(1.15))
    }

    @Test fun signs() {
        assertEquals("+1.0", LongRunMath.sgn1(1.0)); assertEquals("−0.5", LongRunMath.sgn1(-0.5)); assertEquals("0.0", LongRunMath.sgn1(-0.01))
        assertEquals("−3", LongRunMath.sgn0(-3.2)); assertEquals("0", LongRunMath.sgn0(0.2))
        assertEquals(6, LongRunMath.kjMiles(10)); assertEquals(12, LongRunMath.kjMiles(20))
    }
}
