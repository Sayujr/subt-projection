package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which Garmin activity a Wattson run belongs to: time overlap (made-up times). */
class WattsonMatchTest {
    private val t0 = 1_700_000_000_000L
    private fun min(m: Int) = m * 60_000L
    private fun act(id: String, startMin: Int, lenMin: Int) = WattsonMatch.Act(id, t0 + min(startMin), lenMin * 60L)

    @Test fun overlapOfTwoRanges() {
        assertEquals(min(10), WattsonMatch.overlapMs(0, min(30), min(20), min(50)))
        assertEquals(0L, WattsonMatch.overlapMs(0, min(10), min(20), min(30)))
        assertEquals(min(10), WattsonMatch.overlapMs(0, min(60), min(20), min(30)))
    }

    @Test fun picksTheActivityThatOverlapsMost() {
        // Wattson 0–60 min; watch started 4 min late (no longer matched by the old 2-minute start rule)
        val acts = listOf(act("late", 4, 58), act("other", 50, 30))
        assertEquals("late", WattsonMatch.match(t0, t0 + min(60), acts))
    }

    @Test fun needsHalfOfTheShorterRange() {
        // a 20 min activity of which 10 min overlap: exactly half qualifies
        assertEquals("a", WattsonMatch.match(t0, t0 + min(60), listOf(act("a", 50, 20))))
        // 9 of 20 min: not enough
        assertNull(WattsonMatch.match(t0, t0 + min(60), listOf(act("a", 51, 20))))
        // no overlap at all
        assertNull(WattsonMatch.match(t0, t0 + min(60), listOf(act("a", 70, 30), act("b", -40, 30))))
    }

    @Test fun shortWattsonRunInsideALongActivity() {
        // Wattson stopped after 10 min while the watch ran 90: all of the shorter range overlaps
        assertEquals("long", WattsonMatch.match(t0 + min(5), t0 + min(15), listOf(act("long", 0, 90))))
    }

    @Test fun biggerOverlapWinsOverCloserStart() {
        val acts = listOf(act("closeStart", 1, 25), act("bigOverlap", 10, 60))
        assertEquals("bigOverlap", WattsonMatch.match(t0, t0 + min(70), acts))
    }

    @Test fun noLengthFallsBackToTheStartRule() {
        // an old run file without an end: starts within 2 minutes
        assertEquals("a", WattsonMatch.match(t0, t0, listOf(act("a", 1, 40))))
        assertNull(WattsonMatch.match(t0, t0, listOf(act("a", 3, 40))))
        // an activity without an elapsed time
        assertEquals("b", WattsonMatch.match(t0, t0 + min(40), listOf(WattsonMatch.Act("b", t0 + 60_000L, 0L))))
        // a real overlap beats the fallback
        assertEquals("c", WattsonMatch.match(t0, t0 + min(40), listOf(WattsonMatch.Act("b", t0, 0L), act("c", 2, 40))))
    }

    @Test fun nothingToMatch() {
        assertNull(WattsonMatch.match(t0, t0 + min(30), emptyList()))
    }
}
