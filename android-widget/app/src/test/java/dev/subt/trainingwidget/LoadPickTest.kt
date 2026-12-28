package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The load chooser's rule and text. Plain JUnit, made-up loads. */
class LoadPickTest {
    private fun l(hr: Int?, pw: Int?, pace: Int?, cur: Int?) = LoadPick.Loads(hr, pw, pace, cur)

    private fun p(hr: Int, pw: Int, pace: Int) = LoadPick.pick(hr, pw, pace).load

    @Test fun hrWhenItIsAtOrAbovePowerElsePower() {
        assertEquals(64, p(64, 60, 58))
        assertEquals(60, p(60, 60, 52))
        assertEquals("HR just under: power", 62, p(60, 62, 55))
    }

    @Test fun muchLowerHrTakesPowerDownABit() {
        assertEquals("a third of the gap", 85, p(76, 90, 80))
        assertEquals("pace backs power: a sixth", 88, p(76, 90, 89))
    }

    @Test fun paceWhenHighestUnlessItIsFarOff() {
        assertEquals(104, p(95, 100, 104))
        assertEquals("over 5% off: the rest of the rule", 100, p(100, 98, 112))
        assertEquals("two points on a short run is close", 32, p(29, 30, 32))
        assertEquals(30, p(30, 29, 33))
    }

    @Test fun neverOutsideTheThree() {
        for (h in 20..120 step 7) for (w in 20..120 step 7) for (g in 20..120 step 7)
            assertTrue("$h $w $g", p(h, w, g) in minOf(h, w, g)..maxOf(h, w, g))
    }

    @Test fun handEditedNeedsAllThreeAndADifferentLoad() {
        assertTrue(LoadPick.handEdited(l(50, 60, 45, 55)))
        assertFalse("still the HR load", LoadPick.handEdited(l(50, 60, 45, 50)))
        assertFalse("no pace load", LoadPick.handEdited(l(50, 60, null, 55)))
        assertFalse("no load at all", LoadPick.handEdited(l(50, 60, 45, null)))
        assertTrue(LoadPick.untouched(l(50, 60, 45, 50)))
        assertFalse(LoadPick.untouched(l(50, 60, 45, 52)))
        assertFalse("no HR load", LoadPick.untouched(l(null, 60, 45, 60)))
    }

    @Test fun typicalNeedsAllThree() {
        assertEquals(68, LoadPick.typical(l(64, 70, 61, 64))!!.load)
        assertNull(LoadPick.typical(l(64, 70, null, 64)))
    }

    @Test fun typedLoads() {
        assertEquals(80, LoadPick.parseLoad("80"))
        assertEquals(80, LoadPick.parseLoad(" 80 "))
        assertEquals(81, LoadPick.parseLoad("80.6"))
        assertEquals(81, LoadPick.parseLoad("80,6"))
        assertEquals(0, LoadPick.parseLoad("0"))
        assertNull(LoadPick.parseLoad("abc"))
        assertNull(LoadPick.parseLoad(""))
        assertNull(LoadPick.parseLoad(null))
        assertNull(LoadPick.parseLoad("-3"))
        assertNull(LoadPick.parseLoad("5000"))
    }

    @Test fun texts() {
        val run = l(64, 70, 61, 64)
        assertEquals("now: 64 (HR)", LoadPick.nowLabel(run))
        assertEquals("now: 66 (yours)", LoadPick.nowLabel(l(64, 70, 61, 66)))
        assertEquals("Tempo · HR 64 · Power 70 · Pace 61", LoadPick.noticeLine("Tempo", run))
        assertEquals("Tempo · HR 64 · Power 70 · Pace 61\nTypical 68. Keeping 64 (HR) unless you choose.", LoadPick.noticeText("Tempo", run, 68))
        assertEquals("Tempo · HR 64 · Power 70\nKeeping 64 (HR) unless you choose.", LoadPick.noticeText("Tempo", l(64, 70, null, 64), null))
        assertEquals("Typical 64: HR is higher than power, so HR.", LoadPick.typicalNote(LoadPick.typical(l(64, 60, 58, 64))))
        assertEquals("Typical 60: pace is too far above the others; HR and power agree, so that.", LoadPick.typicalNote(LoadPick.typical(l(60, 60, 70, 60))))
        assertEquals("Typical needs all three loads.", LoadPick.typicalNote(null))
    }
}
