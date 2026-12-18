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
}
