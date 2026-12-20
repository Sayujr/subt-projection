package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The load chooser's formula, learned offset and text. Plain JUnit, made-up loads. */
class LoadPickTest {
    private fun l(hr: Int?, pw: Int?, pace: Int?, cur: Int?) = LoadPick.Loads(hr, pw, pace, cur)

    @Test fun formulaIsHalfwayBetweenMiddleAndAverage() {
        // middle 50, average (40+50+90)/3 = 60 → 55
        assertEquals(55.0, LoadPick.raw(40, 50, 90), 1e-9)
        assertEquals(55, LoadPick.formula(90, 40, 50))
        // order doesn't matter
        assertEquals(LoadPick.formula(40, 50, 90), LoadPick.formula(50, 90, 40))
        // all equal
        assertEquals(30, LoadPick.formula(30, 30, 30))
        // middle 20, average 21 → 20.5 rounds half up to 21
        assertEquals(20.5, LoadPick.raw(10, 20, 33), 1e-9)
        assertEquals(21, LoadPick.formula(10, 20, 33))
        // middle 61, average 62.333… → 61.67 → 62
        assertEquals(62, LoadPick.formula(58, 61, 68))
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

    @Test fun offsetIsTheAverageMissOfYourPicks() {
        // formula(50,60,45) = round((50 + 51.67)/2) = round(50.83) = 51
        assertEquals(51, LoadPick.formula(50, 60, 45))
        val rows = listOf(
            l(50, 60, 45, 53),   // +2
            l(50, 60, 45, 50),   // untouched: ignored
            l(50, 60, 45, 55),   // +4
            l(50, 60, null, 70), // no pace: ignored
        )
        val (off, n) = LoadPick.offset(rows)
        assertEquals(3.0, off, 1e-9)
        assertEquals(2, n)
        assertEquals(0.0 to 0, LoadPick.offset(emptyList()))
        assertEquals("nothing hand-set", 0.0 to 0, LoadPick.offset(listOf(l(50, 60, 45, 50))))
    }

    @Test fun offsetIsClippedAndUsesTheNewest30() {
        val far = List(10) { l(50, 60, 45, 71) }   // +20 each
        val (off, _) = LoadPick.offset(far)
        assertEquals(LoadPick.CLIP, off, 1e-9)
        val low = List(4) { l(50, 60, 45, 31) }    // −20 each
        assertEquals(-LoadPick.CLIP, LoadPick.offset(low).first, 1e-9)
        // newest first: 30 picks of +1, then 20 older ones of −10 that are left out
        val rows = List(30) { l(50, 60, 45, 52) } + List(20) { l(50, 60, 45, 41) }
        val (o2, n2) = LoadPick.offset(rows)
        assertEquals(1.0, o2, 1e-9)
        assertEquals(30, n2)
    }

    @Test fun typicalAddsTheOffset() {
        val run = l(64, 70, 61, 64)   // middle 64, average 65 → 64.5 → 65
        assertEquals(65, LoadPick.typical(run, 0.0))
        assertEquals(67, LoadPick.typical(run, 1.6))
        assertEquals(63, LoadPick.typical(run, -2.4))
        assertNull("needs all three", LoadPick.typical(l(64, 70, null, 64), 0.0))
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
        assertEquals("Tempo · HR 64 · Power 70 · Pace 61\nTypical 65. Keeping 64 (HR) unless you choose.", LoadPick.noticeText("Tempo", run, 65))
        assertEquals("Tempo · HR 64 · Power 70\nKeeping 64 (HR) unless you choose.", LoadPick.noticeText("Tempo", l(64, 70, null, 64), null))
        assertTrue(LoadPick.typicalNote(12).endsWith("Learned from your last 12 picks."))
        assertTrue(LoadPick.typicalNote(1).endsWith("last 1 pick."))
        assertTrue(LoadPick.typicalNote(0).contains("No hand-set loads"))
    }
}
