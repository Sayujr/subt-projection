package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StepCurveTest {
    @Test fun tapAndSwitchRules() {
        // the switch opens work steps only
        assertTrue(StepCurve.isOpen(StepCurve.Tap.NONE, allCurves = true, workStep = true))
        assertFalse(StepCurve.isOpen(StepCurve.Tap.NONE, allCurves = true, workStep = false))
        assertFalse(StepCurve.isOpen(StepCurve.Tap.NONE, allCurves = false, workStep = true))
        // a tap wins over the switch either way
        assertFalse(StepCurve.isOpen(StepCurve.Tap.CLOSED, allCurves = true, workStep = true))
        assertTrue(StepCurve.isOpen(StepCurve.Tap.OPEN, allCurves = false, workStep = false))
        assertEquals(StepCurve.Tap.CLOSED, StepCurve.afterTap(shownNow = true))
        assertEquals(StepCurve.Tap.OPEN, StepCurve.afterTap(shownNow = false))
    }

    @Test fun zonesAndSmoothing() {
        assertEquals(StepCurve.Zone.UNDER, StepCurve.zone(318.0, 319.0, 330.0))
        assertEquals(StepCurve.Zone.IN, StepCurve.zone(319.0, 319.0, 330.0))
        assertEquals(StepCurve.Zone.OVER, StepCurve.zone(331.0, 319.0, 330.0))
        assertEquals(StepCurve.Zone.NONE, StepCurve.zone(300.0, null, null))
        val s = StepCurve.smooth(listOf(300.0, null, 330.0, 330.0), 2)
        assertEquals(300.0, s[0]!!, 0.01); assertEquals(300.0, s[1]!!, 0.01); assertEquals(330.0, s[2]!!, 0.01); assertEquals(330.0, s[3]!!, 0.01)
        assertNull(StepCurve.smooth(listOf<Double?>(null), 3)[0])
    }

    @Test fun heartRateBands() {
        val S = StepCurve.HrScheme.SUBT; val E = StepCurve.HrScheme.EASY; val L = StepCurve.HrScheme.LONG
        assertEquals(StepCurve.C_GREY, StepCurve.hrColor(154.9, S, 153.0))
        assertEquals(StepCurve.C_YELLOW, StepCurve.hrColor(155.0, S, 153.0))
        assertEquals(StepCurve.C_GREEN, StepCurve.hrColor(165.0, S, 153.0))
        assertEquals(StepCurve.C_GREEN, StepCurve.hrColor(172.0, S, 153.0))
        assertEquals(StepCurve.C_ORANGE, StepCurve.hrColor(173.0, S, 153.0))
        assertEquals(StepCurve.C_DARK_ORANGE, StepCurve.hrColor(176.0, S, 153.0))
        assertEquals(StepCurve.C_RED, StepCurve.hrColor(177.0, S, 153.0))
        assertEquals(StepCurve.C_GREEN, StepCurve.hrColor(124.0, E, 153.0))
        assertEquals(StepCurve.C_LIGHT_GREEN, StepCurve.hrColor(130.0, E, 153.0))
        assertEquals(StepCurve.C_ORANGE, StepCurve.hrColor(135.0, E, 153.0))
        assertEquals(StepCurve.C_RED, StepCurve.hrColor(145.0, E, 153.0))
        assertEquals(StepCurve.C_YELLOW, StepCurve.hrColor(130.0, L, 153.0))
        assertEquals(StepCurve.C_DARK_GREEN, StepCurve.hrColor(140.0, L, 153.0))
        assertEquals(StepCurve.C_LIME, StepCurve.hrColor(153.0, L, 153.0))
        assertEquals(StepCurve.C_RED, StepCurve.hrColor(154.0, L, 153.0))
        assertEquals(listOf(135.0, 150.0), StepCurve.hrLines(L, 150.0))
    }
}
